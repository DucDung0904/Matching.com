package com.matching.server.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.chat.ChatDtos.*;
import com.matching.server.entity.*;
import com.matching.server.repository.*;
import com.matching.server.security.JwtService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Bộ kiểm thử tích hợp toàn diện trên schema kiểm thử matching_p2p_qa_test (KHÔNG chạm matching_p2p_db):
 * - Chèn lô idempotent & cập nhật conversations 1 lần/lô
 * - Phân trang Keyset ổn định khi có tin mới chen vào
 * - Kéo tin Offline + ACK watermark + hết hạn TTL có thông báo
 * - Bảo mật: JWT bắt buộc, chống IDOR, chặn 2 chiều, rate limit (429), backpressure (503), feature flag (false/true), kiểm tra media
 * - Retention job theo lô + xuất NDJSON.gz + xóa ngay khi hủy match / xóa tài khoản + dọn tệp media
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatLocalFirstIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtService jwtService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private ChatProperties chatProperties;
    @Autowired private ChatRateLimiter chatRateLimiter;
    @Autowired private ChatBatchWriteService batchWriteService;
    @Autowired private ChatMediaService mediaService;
    @Autowired private ChatRetentionJob retentionJob;

    private User userA;
    private User userB;
    private User userOutsider;
    private String tokenA;
    private String tokenB;
    private String tokenOutsider;
    private MatchRecord matchAB;

    @BeforeEach
    void setupFixtures() {
        chatProperties.getSync().setEnabled(true);
        chatRateLimiter.resetAll();
        batchWriteService.setWorkersPausedForTest(false);

        jdbcTemplate.update("DELETE FROM chat_media");
        jdbcTemplate.update("DELETE FROM messages");
        jdbcTemplate.update("DELETE FROM conversations");
        userBlockRepository.deleteAll();
        matchRecordRepository.deleteAll();

        String suffix = String.valueOf(System.nanoTime() % 1_000_000L);
        userA = createUser("chat_a_" + suffix, "Minh A");
        userB = createUser("chat_b_" + suffix, "Lan B");
        userOutsider = createUser("chat_c_" + suffix, "Outsider C");

        matchAB = matchRecordRepository.save(new MatchRecord(userA, userB));
        tokenA = "Bearer " + jwtService.generateToken(userA.getId(), userA.getUsername());
        tokenB = "Bearer " + jwtService.generateToken(userB.getId(), userB.getUsername());
        tokenOutsider = "Bearer " + jwtService.generateToken(userOutsider.getId(), userOutsider.getUsername());
    }

    private User createUser(String username, String displayName) {
        User u = userRepository.save(new User(username, username + "@test.local", "hashed"));
        Profile p = new Profile();
        p.setUser(u);
        p.setDisplayName(displayName);
        p.setAge(24);
        p.setGender(Gender.MALE);
        p.setInterestedIn(Gender.ALL);
        p.setBio("Test user bio");
        p.setInterests("Music,Coffee");
        profileRepository.save(p);
        return u;
    }

    @Test
    @DisplayName("1. Ghi lô idempotent + cập nhật conversations chính xác 1 lần/lô, gửi trùng không sinh bản ghi thứ 2")
    void idempotentBatchSyncAndSingleConversationUpdate() throws Exception {
        long baseTime = System.currentTimeMillis() - 60_000L;
        List<SyncMessageItem> firstBatch = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            firstBatch.add(new SyncMessageItem(
                    UUID.randomUUID().toString(),
                    userB.getId(),
                    null,
                    ChatDtos.MSG_TYPE_TEXT,
                    "Tin nhắn lô #" + i,
                    null, null, null, null,
                    baseTime + i * 100L
            ));
        }

        MvcResult res1 = mockMvc.perform(post("/api/chat/sync")
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(firstBatch))))
                .andExpect(status().isOk())
                .andReturn();

        ChatSyncUploadResponse upload1 = objectMapper.readValue(
                res1.getResponse().getContentAsString(), ChatSyncUploadResponse.class);
        assertThat(upload1.newlyInsertedCount()).isEqualTo(25);
        assertThat(upload1.duplicateIgnoredCount()).isEqualTo(0);
        assertThat(upload1.acceptedItems()).hasSize(25);

        long convId = upload1.acceptedItems().get(0).conversationId();
        Map<String, Long> firstServerIds = new HashMap<>();
        for (AcceptedMessageRef ref : upload1.acceptedItems()) {
            firstServerIds.put(ref.clientMsgId(), ref.serverId());
        }

        // Gửi lại ĐÚNG 25 tin cũ + thêm 5 tin mới trong cùng 1 lô
        List<SyncMessageItem> secondBatch = new ArrayList<>(firstBatch);
        for (int i = 26; i <= 30; i++) {
            secondBatch.add(new SyncMessageItem(
                    UUID.randomUUID().toString(),
                    userB.getId(),
                    convId,
                    ChatDtos.MSG_TYPE_TEXT,
                    "Tin mới #" + i,
                    null, null, null, null,
                    baseTime + i * 100L
            ));
        }

        MvcResult res2 = mockMvc.perform(post("/api/chat/sync")
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(secondBatch))))
                .andExpect(status().isOk())
                .andReturn();

        ChatSyncUploadResponse upload2 = objectMapper.readValue(
                res2.getResponse().getContentAsString(), ChatSyncUploadResponse.class);
        assertThat(upload2.newlyInsertedCount()).isEqualTo(5);
        assertThat(upload2.duplicateIgnoredCount()).isEqualTo(25);
        assertThat(upload2.acceptedItems()).hasSize(30);

        // Kiểm tra bất biến: 0 bản ghi trùng, serverId cũ không đổi, unread_count của B đúng bằng 30
        Integer totalRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM messages WHERE conversation_id = ?", Integer.class, convId);
        assertThat(totalRows).isEqualTo(30);

        for (AcceptedMessageRef ref : upload2.acceptedItems()) {
            if (firstServerIds.containsKey(ref.clientMsgId())) {
                assertThat(ref.serverId()).isEqualTo(firstServerIds.get(ref.clientMsgId()));
            }
        }

        MvcResult convListRes = mockMvc.perform(get("/api/chat/conversations")
                        .header("Authorization", tokenB))
                .andExpect(status().isOk())
                .andReturn();
        ConversationSummaryDto[] bConvs = objectMapper.readValue(
                convListRes.getResponse().getContentAsString(), ConversationSummaryDto[].class);
        assertThat(bConvs).hasSize(1);
        assertThat(bConvs[0].unreadCount()).isEqualTo(30);
    }

    @Test
    @DisplayName("2. Phân trang KEYSET ổn định đúng thứ tự, không sót/trùng khi có tin mới chen vào giữa chừng")
    void keysetPaginationStableUnderConcurrentInserts() throws Exception {
        long baseTime = System.currentTimeMillis() - 120_000L;
        List<SyncMessageItem> batch75 = new ArrayList<>();
        for (int i = 1; i <= 75; i++) {
            batch75.add(new SyncMessageItem(
                    UUID.randomUUID().toString(),
                    userB.getId(),
                    null,
                    ChatDtos.MSG_TYPE_TEXT,
                    "MSG-" + i,
                    null, null, null, null,
                    baseTime + i * 50L
            ));
        }

        ChatSyncUploadResponse up = objectMapper.readValue(
                mockMvc.perform(post("/api/chat/sync")
                                .header("Authorization", tokenA)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(batch75))))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncUploadResponse.class
        );
        long convId = up.acceptedItems().get(0).conversationId();

        // Trang 1 (mới nhất 30 tin: 46..75)
        KeysetHistoryResponse page1 = objectMapper.readValue(
                mockMvc.perform(get("/api/chat/conversations/" + convId + "/messages")
                                .param("limit", "30")
                                .header("Authorization", tokenB))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                KeysetHistoryResponse.class
        );
        assertThat(page1.messages()).hasSize(30);
        assertThat(page1.hasMore()).isTrue();
        assertThat(page1.messages().get(0).body()).isEqualTo("MSG-46");
        assertThat(page1.messages().get(29).body()).isEqualTo("MSG-75");

        // Chen thêm 10 tin mới (76..85) GIỮA lúc B đang cuộn lịch sử cũ!
        List<SyncMessageItem> burst = new ArrayList<>();
        for (int i = 76; i <= 85; i++) {
            burst.add(new SyncMessageItem(
                    UUID.randomUUID().toString(),
                    userB.getId(),
                    convId,
                    ChatDtos.MSG_TYPE_TEXT,
                    "MSG-" + i,
                    null, null, null, null,
                    baseTime + i * 50L
            ));
        }
        mockMvc.perform(post("/api/chat/sync")
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(burst))))
                .andExpect(status().isOk());

        // Trang 2 (before=nextBeforeId của trang 1 -> phải là 16..45, KHÔNG trùng 46, KHÔNG sót!)
        KeysetHistoryResponse page2 = objectMapper.readValue(
                mockMvc.perform(get("/api/chat/conversations/" + convId + "/messages")
                                .param("before", String.valueOf(page1.nextBeforeId()))
                                .param("limit", "30")
                                .header("Authorization", tokenB))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                KeysetHistoryResponse.class
        );
        assertThat(page2.messages()).hasSize(30);
        assertThat(page2.hasMore()).isTrue();
        assertThat(page2.messages().get(0).body()).isEqualTo("MSG-16");
        assertThat(page2.messages().get(29).body()).isEqualTo("MSG-45");

        // Trang 3 (1..15, hasMore=false)
        KeysetHistoryResponse page3 = objectMapper.readValue(
                mockMvc.perform(get("/api/chat/conversations/" + convId + "/messages")
                                .param("before", String.valueOf(page2.nextBeforeId()))
                                .param("limit", "30")
                                .header("Authorization", tokenB))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                KeysetHistoryResponse.class
        );
        assertThat(page3.messages()).hasSize(15);
        assertThat(page3.hasMore()).isFalse();
        assertThat(page3.messages().get(0).body()).isEqualTo("MSG-1");
        assertThat(page3.messages().get(14).body()).isEqualTo("MSG-15");

        Set<Long> uniqueIds = new HashSet<>();
        List<ChatMessageDto> combined = new ArrayList<>();
        combined.addAll(page3.messages());
        combined.addAll(page2.messages());
        combined.addAll(page1.messages());
        for (int i = 0; i < combined.size(); i++) {
            assertThat(uniqueIds.add(combined.get(i).id())).isTrue();
            assertThat(combined.get(i).body()).isEqualTo("MSG-" + (i + 1));
        }
        assertThat(uniqueIds).hasSize(75);
    }

    @Test
    @DisplayName("3. Giao tin Offline: B kéo tin đúng thứ tự -> ACK mốc -> tin quá TTL hết hạn có thông báo cho A")
    void offlinePullWatermarkAckAndTtlExpiry() throws Exception {
        long now = System.currentTimeMillis();
        List<SyncMessageItem> msgs = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            msgs.add(new SyncMessageItem(
                    UUID.randomUUID().toString(), userB.getId(), null, 1,
                    "Offline #" + i, null, null, null, null, now + i * 10L
            ));
        }
        ChatSyncUploadResponse up = objectMapper.readValue(
                mockMvc.perform(post("/api/chat/sync")
                                .header("Authorization", tokenA)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(msgs))))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncUploadResponse.class
        );
        long convId = up.acceptedItems().get(0).conversationId();
        long maxId = up.acceptedItems().stream().mapToLong(AcceptedMessageRef::serverId).max().orElse(0L);

        // B online trở lại và kéo tin offline
        ChatSyncPullResponse pull = objectMapper.readValue(
                mockMvc.perform(get("/api/chat/sync").param("since", "0").header("Authorization", tokenB))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncPullResponse.class
        );
        assertThat(pull.messages()).hasSize(5);
        assertThat(pull.messages().get(0).body()).isEqualTo("Offline #1");
        assertThat(pull.messages().get(4).body()).isEqualTo("Offline #5");

        // B ACK mốc đã nhận & đã đọc -> unreadCount về 0
        SyncAckResponse ack = objectMapper.readValue(
                mockMvc.perform(post("/api/chat/sync/ack")
                                .header("Authorization", tokenB)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new SyncAckRequest(convId, maxId, maxId))))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                SyncAckResponse.class
        );
        assertThat(ack.deliveredMessageId()).isEqualTo(maxId);
        assertThat(ack.lastReadMessageId()).isEqualTo(maxId);
        assertThat(ack.unreadCount()).isEqualTo(0);

        // A gửi thêm 1 tin mới khi B offline rất lâu -> mô phỏng quá TTL (expires_at quá khứ)
        String expiredClientId = UUID.randomUUID().toString();
        ChatSyncUploadResponse up2 = objectMapper.readValue(
                mockMvc.perform(post("/api/chat/sync")
                                .header("Authorization", tokenA)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(List.of(
                                        new SyncMessageItem(expiredClientId, userB.getId(), convId, 1,
                                                "Tin quá hạn TTL", null, null, null, null, now + 999L)
                                )))))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncUploadResponse.class
        );
        long expiredMsgId = up2.acceptedItems().get(0).serverId();
        jdbcTemplate.update("UPDATE messages SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)), expiredMsgId);

        // Chạy quét quá hạn TTL -> sinh thông báo cho người gửi A
        List<ExpiredMessageNoticeDto> notices = retentionJob.processExpiredOfflineNotifications();
        assertThat(notices).hasSize(1);
        assertThat(notices.get(0).clientMsgId()).isEqualTo(expiredClientId);

        // B kéo lại sau khi tin đã quá TTL -> không còn nhận tin đã hết hạn đó
        ChatSyncPullResponse pullAfterTtl = objectMapper.readValue(
                mockMvc.perform(get("/api/chat/sync")
                                .param("since", String.valueOf(maxId))
                                .header("Authorization", tokenB))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncPullResponse.class
        );
        assertThat(pullAfterTtl.messages()).isEmpty();

        // A kéo sync thấy thông báo tin quá hạn
        ChatSyncPullResponse senderPull = objectMapper.readValue(
                mockMvc.perform(get("/api/chat/sync").param("since", String.valueOf(expiredMsgId)).header("Authorization", tokenA))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncPullResponse.class
        );
        assertThat(senderPull.expiredNotifications()).extracting(ExpiredMessageNoticeDto::clientMsgId)
                .contains(expiredClientId);
    }

    @Test
    @DisplayName("4. Bảo mật: JWT, chống IDOR, chặn 2 chiều, Rate Limit (429), Backpressure (503), Media validation & Feature Flag")
    void securityBlockRateLimitBackpressureAndFeatureFlag() throws Exception {
        // 4.1 Thiếu JWT / JWT giả -> 401
        mockMvc.perform(get("/api/chat/conversations")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/chat/conversations").header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized());

        // Tạo hội thoại A-B + upload media PNG hợp lệ
        byte[] validPng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        MockMultipartFile pngFile = new MockMultipartFile("file", "photo.png", "image/png", validPng);
        MediaUploadResponse uploaded = objectMapper.readValue(
                mockMvc.perform(multipart("/api/chat/media")
                                .file(pngFile)
                                .param("partnerUserId", String.valueOf(userB.getId()))
                                .header("Authorization", tokenA))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                MediaUploadResponse.class
        );
        long convId = uploaded.conversationId();

        // 4.2 Kiểm tra loại tệp & magic bytes giả mạo bị từ chối (400)
        MockMultipartFile fakePng = new MockMultipartFile("file", "evil.png", "image/png", "NOT_A_PNG".getBytes());
        mockMvc.perform(multipart("/api/chat/media")
                        .file(fakePng)
                        .param("conversationId", String.valueOf(convId))
                        .header("Authorization", tokenA))
                .andExpect(status().isBadRequest());

        MockMultipartFile exeFile = new MockMultipartFile("file", "hack.exe", "application/x-msdownload", new byte[]{1, 2, 3, 4});
        mockMvc.perform(multipart("/api/chat/media")
                        .file(exeFile)
                        .param("conversationId", String.valueOf(convId))
                        .header("Authorization", tokenA))
                .andExpect(status().isBadRequest());

        // 4.3 Chống IDOR: Outsider C không đọc được lịch sử, không ACK, không tải media của A-B -> 403
        mockMvc.perform(get("/api/chat/conversations/" + convId + "/messages")
                        .header("Authorization", tokenOutsider))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/chat/media/" + uploaded.mediaRef())
                        .header("Authorization", tokenOutsider))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/chat/sync/ack")
                        .header("Authorization", tokenOutsider)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SyncAckRequest(convId, 1L, 1L))))
                .andExpect(status().isForbidden());

        // 4.4 Chặn hai chiều: B chặn A -> cả A lẫn B đều bị từ chối đồng bộ, không đọc lịch sử, ẩn khỏi danh sách hội thoại
        userBlockRepository.save(new UserBlock(userB.getId(), userA.getId(), "BLOCK", "spam"));

        ChatSyncUploadResponse blockedSyncA = objectMapper.readValue(
                mockMvc.perform(post("/api/chat/sync")
                                .header("Authorization", tokenA)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(List.of(
                                        new SyncMessageItem(UUID.randomUUID().toString(), userB.getId(), convId, 1,
                                                "A gửi sau khi bị B chặn", null, null, null, null, System.currentTimeMillis())
                                )))))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                ChatSyncUploadResponse.class
        );
        assertThat(blockedSyncA.acceptedItems()).isEmpty();
        assertThat(blockedSyncA.rejectedItems()).hasSize(1);
        assertThat(blockedSyncA.rejectedItems().get(0).code()).isEqualTo("FORBIDDEN");

        mockMvc.perform(get("/api/chat/conversations/" + convId + "/messages").header("Authorization", tokenA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/chat/conversations/" + convId + "/messages").header("Authorization", tokenB))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/chat/conversations").header("Authorization", tokenA))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
        mockMvc.perform(get("/api/chat/conversations").header("Authorization", tokenB))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));

        // Gỡ chặn để test tiếp Rate Limit & Backpressure
        userBlockRepository.deleteAll();

        // 4.5 Rate limit cho /api/chat/sync -> 429 + Retry-After
        int origSyncRate = chatProperties.getRateLimit().getSyncPerMinute();
        try {
            chatRateLimiter.resetAll();
            chatProperties.getRateLimit().setSyncPerMinute(2);
            mockMvc.perform(get("/api/chat/sync").header("Authorization", tokenA)).andExpect(status().isOk());
            mockMvc.perform(get("/api/chat/sync").header("Authorization", tokenA)).andExpect(status().isOk());
            mockMvc.perform(get("/api/chat/sync").header("Authorization", tokenA))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().exists("Retry-After"));
        } finally {
            chatProperties.getRateLimit().setSyncPerMinute(origSyncRate);
            chatRateLimiter.resetAll();
        }

        // 4.6 Backpressure khi BlockingQueue đầy -> 503 + Retry-After (không mất âm thầm)
        long origOfferTimeout = chatProperties.getSync().getWriteQueueOfferTimeoutMs();
        try {
            chatProperties.getSync().setWriteQueueOfferTimeoutMs(30L);
            batchWriteService.setWorkersPausedForTest(true);
            batchWriteService.reconfigureQueueCapacityForTest(1);

            // Lấp đầy slot duy nhất trên hàng đợi bằng 1 luồng nền
            SyncMessageItem item1 = new SyncMessageItem(UUID.randomUUID().toString(), userB.getId(), convId, 1,
                    "Queue slot 1", null, null, null, null, System.currentTimeMillis());
            Thread filler = new Thread(() -> {
                try {
                    batchWriteService.submitSyncBatch(userA.getId(), new ChatSyncUploadRequest(List.of(item1)));
                } catch (Exception ignored) {}
            });
            filler.start();
            Thread.sleep(60);

            // Yêu cầu thứ 2 khi queue đầy -> phải trả 503 CHAT_WRITE_QUEUE_FULL + Retry-After
            SyncMessageItem item2 = new SyncMessageItem(UUID.randomUUID().toString(), userB.getId(), convId, 1,
                    "Queue overflow", null, null, null, null, System.currentTimeMillis());
            mockMvc.perform(post("/api/chat/sync")
                            .header("Authorization", tokenA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(List.of(item2)))))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.error").value("CHAT_WRITE_QUEUE_FULL"));

            batchWriteService.setWorkersPausedForTest(false);
            filler.join(3000);
        } finally {
            batchWriteService.setWorkersPausedForTest(false);
            batchWriteService.reconfigureQueueCapacityForTest(chatProperties.getSync().getWriteQueueCapacity());
            chatProperties.getSync().setWriteQueueOfferTimeoutMs(origOfferTimeout);
        }

        // 4.7 Feature Flag OFF -> /api/chat/config trả enabled=false, /api/chat/sync trả 503 CHAT_SYNC_DISABLED,
        // nhưng các API cũ như /api/matches vẫn hoạt động 200 bình thường!
        try {
            chatProperties.getSync().setEnabled(false);
            mockMvc.perform(get("/api/chat/config").header("Authorization", tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(false));
            mockMvc.perform(get("/api/chat/conversations").header("Authorization", tokenA))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error").value("CHAT_SYNC_DISABLED"));
            mockMvc.perform(get("/api/matches").header("Authorization", tokenA))
                    .andExpect(status().isOk());
        } finally {
            chatProperties.getSync().setEnabled(true);
        }
    }

    @Test
    @DisplayName("5. Retention theo lô + xuất NDJSON.gz + dọn media, và xóa ngay khi Hủy Match / Xóa Tài Khoản")
    void retentionArchiveAndImmediatePurgeOnUnmatchAndAccountDelete() throws Exception {
        byte[] validPng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 9, 8, 7, 6};
        MediaUploadResponse oldMedia = objectMapper.readValue(
                mockMvc.perform(multipart("/api/chat/media")
                                .file(new MockMultipartFile("file", "old.png", "image/png", validPng))
                                .param("partnerUserId", String.valueOf(userB.getId()))
                                .header("Authorization", tokenA))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                MediaUploadResponse.class
        );
        long convId = oldMedia.conversationId();
        Path oldMediaDisk = mediaService.resolveStorageRoot().resolve("conv_" + convId + "/" + oldMedia.mediaRef() + ".png");
        assertThat(Files.exists(oldMediaDisk)).isTrue();

        long oldTime = Instant.now().minus(100, ChronoUnit.DAYS).toEpochMilli();
        long recentTime = Instant.now().minus(2, ChronoUnit.DAYS).toEpochMilli();

        // Nạp 120 tin cũ (kèm media ở tin #1) và 10 tin mới
        for (int offset = 0; offset < 120; offset += 60) {
            List<SyncMessageItem> chunk = new ArrayList<>();
            for (int i = offset + 1; i <= offset + 60; i++) {
                chunk.add(new SyncMessageItem(
                        UUID.randomUUID().toString(), userB.getId(), convId,
                        i == 1 ? ChatDtos.MSG_TYPE_IMAGE : ChatDtos.MSG_TYPE_TEXT,
                        "Old #" + i,
                        i == 1 ? oldMedia.mediaRef() : null,
                        i == 1 ? oldMedia.sizeBytes() : null,
                        i == 1 ? oldMedia.mimeType() : null,
                        i == 1 ? oldMedia.sha256() : null,
                        oldTime + i * 100L
                ));
            }
            mockMvc.perform(post("/api/chat/sync")
                            .header("Authorization", tokenA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(chunk))))
                    .andExpect(status().isOk());
        }

        List<SyncMessageItem> recentChunk = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            recentChunk.add(new SyncMessageItem(
                    UUID.randomUUID().toString(), userB.getId(), convId, 1,
                    "Recent #" + i, null, null, null, null, recentTime + i * 100L
            ));
        }
        mockMvc.perform(post("/api/chat/sync")
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(recentChunk))))
                .andExpect(status().isOk());

        // Chạy Retention job theo lô 100 dòng + archive NDJSON.gz
        int origDelBatch = chatProperties.getRetention().getBatchDeleteSize();
        long origPause = chatProperties.getRetention().getBatchPauseMs();
        boolean origArchive = chatProperties.getRetention().isArchiveBeforeDelete();
        String origArchiveDir = chatProperties.getRetention().getArchiveDir();
        Path tempArchiveDir = Files.createTempDirectory("chat-retention-test");
        try {
            chatProperties.getRetention().setBatchDeleteSize(100);
            chatProperties.getRetention().setBatchPauseMs(5L);
            chatProperties.getRetention().setArchiveBeforeDelete(true);
            chatProperties.getRetention().setArchiveDir(tempArchiveDir.toString());

            RetentionRunResult res = retentionJob.runRetentionCleanup(Instant.now().minus(90, ChronoUnit.DAYS));
            assertThat(res.deletedMessages()).isEqualTo(120);
            assertThat(res.deletedMediaFiles()).isEqualTo(1);
            assertThat(res.batchesExecuted()).isEqualTo(2);
            assertThat(res.archiveFilePath()).isNotNull();

            // Kiểm tra tệp NDJSON.gz chứa đúng 120 dòng hợp lệ
            Path gzFile = Path.of(res.archiveFilePath());
            assertThat(Files.exists(gzFile)).isTrue();
            int lines = 0;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(Files.newInputStream(gzFile)), StandardCharsets.UTF_8))) {
                while (br.readLine() != null) lines++;
            }
            assertThat(lines).isEqualTo(120);

            // Tệp media của tin cũ đã bị xóa trên đĩa, 10 tin mới vẫn còn nguyên vẹn
            assertThat(Files.exists(oldMediaDisk)).isFalse();
            Integer remaining = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM messages WHERE conversation_id = ?", Integer.class, convId);
            assertThat(remaining).isEqualTo(10);
        } finally {
            chatProperties.getRetention().setBatchDeleteSize(origDelBatch);
            chatProperties.getRetention().setBatchPauseMs(origPause);
            chatProperties.getRetention().setArchiveBeforeDelete(origArchive);
            chatProperties.getRetention().setArchiveDir(origArchiveDir);
        }

        // 5.2 Hủy Match -> XÓA NGAY hội thoại, 10 tin còn lại và tệp media mới tải lên
        MediaUploadResponse unmatchMedia = objectMapper.readValue(
                mockMvc.perform(multipart("/api/chat/media")
                                .file(new MockMultipartFile("file", "unmatch.png", "image/png", validPng))
                                .param("conversationId", String.valueOf(convId))
                                .header("Authorization", tokenA))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                MediaUploadResponse.class
        );
        Path unmatchMediaDisk = mediaService.resolveStorageRoot().resolve("conv_" + convId + "/" + unmatchMedia.mediaRef() + ".png");
        assertThat(Files.exists(unmatchMediaDisk)).isTrue();

        mockMvc.perform(delete("/api/matches/" + matchAB.getId()).header("Authorization", tokenA))
                .andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversations WHERE id = ?", Integer.class, convId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages WHERE conversation_id = ?", Integer.class, convId)).isZero();
        assertThat(Files.exists(unmatchMediaDisk)).isFalse();

        // 5.3 Xóa tài khoản -> XÓA NGAY toàn bộ hội thoại, tin nhắn và media của tài khoản đó
        User disposable = createUser("del_user_" + System.nanoTime() % 100000, "Disposable");
        MatchRecord matchAD = matchRecordRepository.save(new MatchRecord(userA, disposable));
        String tokenDisposable = "Bearer " + jwtService.generateToken(disposable.getId(), disposable.getUsername());

        MediaUploadResponse delMedia = objectMapper.readValue(
                mockMvc.perform(multipart("/api/chat/media")
                                .file(new MockMultipartFile("file", "del.png", "image/png", validPng))
                                .param("partnerUserId", String.valueOf(userA.getId()))
                                .header("Authorization", tokenDisposable))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                MediaUploadResponse.class
        );
        Path delMediaDisk = mediaService.resolveStorageRoot()
                .resolve("conv_" + delMedia.conversationId() + "/" + delMedia.mediaRef() + ".png");
        assertThat(Files.exists(delMediaDisk)).isTrue();

        mockMvc.perform(post("/api/chat/sync")
                        .header("Authorization", tokenDisposable)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(List.of(
                                new SyncMessageItem(UUID.randomUUID().toString(), userA.getId(), delMedia.conversationId(),
                                        1, "Tạm biệt", delMedia.mediaRef(), delMedia.sizeBytes(), delMedia.mimeType(), delMedia.sha256(),
                                        System.currentTimeMillis())
                        )))))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/users/me").header("Authorization", tokenDisposable))
                .andExpect(status().isOk());

        assertThat(userRepository.existsById(disposable.getId())).isFalse();
        assertThat(matchRecordRepository.existsById(matchAD.getId())).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversations WHERE id = ?", Integer.class, delMedia.conversationId())).isZero();
        assertThat(Files.exists(delMediaDisk)).isFalse();
    }
}
