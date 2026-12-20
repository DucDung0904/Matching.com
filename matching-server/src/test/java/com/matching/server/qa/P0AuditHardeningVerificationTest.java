package com.matching.server.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.chat.ChatDtos.ChatSyncUploadRequest;
import com.matching.server.chat.ChatDtos.SyncMessageItem;
import com.matching.server.config.WebSocketStompConfig;
import com.matching.server.dto.AuthDtos;
import com.matching.server.dto.DailyRecommendationDtos.TodayRecommendationsResponse;
import com.matching.server.dto.ExtendedProfileDtos.*;
import com.matching.server.entity.*;
import com.matching.server.matching.service.DailyRecommendationService;
import com.matching.server.repository.*;
import com.matching.server.service.MatchingAppService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Bộ kiểm thử xác minh toàn bộ các bản vá bảo mật, hợp nhất V2, concurrency & V4.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class P0AuditHardeningVerificationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private WebSocketStompConfig webSocketStompConfig;
    @Autowired private MatchingAppService matchingAppService;
    @Autowired private DailyRecommendationService dailyService;

    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private PreferenceRepository preferenceRepository;
    @Autowired private QuestionnaireAnswerRepository qaRepository;
    @Autowired private ProfileInterestRepository profileInterestRepository;
    @Autowired private InterestRepository interestRepository;
    @Autowired private UserStatsRepository userStatsRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private DailyPickRepository dailyPickRepository;
    @Autowired private ImpressionRepository impressionRepository;
    @Autowired private SwipeRepository swipeRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private ConnectSessionRepository connectSessionRepository;

    private User userA, userB, userC;
    private String jwtA, jwtB;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM chat_media");
        jdbcTemplate.update("DELETE FROM messages");
        jdbcTemplate.update("DELETE FROM conversations");
        connectSessionRepository.deleteAll();
        dailyPickRepository.deleteAll();
        impressionRepository.deleteAll();
        matchRecordRepository.deleteAll();
        swipeRepository.deleteAll();
        userBlockRepository.deleteAll();
        qaRepository.deleteAll();
        profileInterestRepository.deleteAll();
        userStatsRepository.deleteAll();
        preferenceRepository.deleteAll();
        profileRepository.deleteAll();
        userRepository.deleteAll();

        // Đảm bảo từ khóa chuẩn "coding" luôn mang nhãn tiếng Việt chuẩn trong schema test
        Interest coding = interestRepository.findByCodeIgnoreCase("coding")
                .orElseGet(() -> new Interest("coding", "Lập trình & Công nghệ", "TECH"));
        coding.setNameVi("Lập trình & Công nghệ");
        coding.setCategory("TECH");
        interestRepository.saveAndFlush(coding);

        AuthDtos.AuthResponse regA = matchingAppService.register(new AuthDtos.RegisterRequest(
                "p0_alice", "p0_alice@qa.local", "Secret#123", "Alice", 23,
                Gender.FEMALE, Gender.MALE, "Thich lap trinh va ca phe", "coding,coffee", null
        ));
        AuthDtos.AuthResponse regB = matchingAppService.register(new AuthDtos.RegisterRequest(
                "p0_bob", "p0_bob@qa.local", "Secret#123", "Bob", 24,
                Gender.MALE, Gender.FEMALE, "Thich lap trinh va am nhac", "coding,music", null
        ));
        AuthDtos.AuthResponse regC = matchingAppService.register(new AuthDtos.RegisterRequest(
                "p0_charlie", "p0_charlie@qa.local", "Secret#123", "Charlie", 25,
                Gender.MALE, Gender.FEMALE, "Thich doc sach", "books", null
        ));

        userA = userRepository.findById(regA.userId()).orElseThrow();
        userB = userRepository.findById(regB.userId()).orElseThrow();
        userC = userRepository.findById(regC.userId()).orElseThrow();
        jwtA = regA.token();
        jwtB = regB.token();
    }

    @Test
    @DisplayName("1. /api/peers và /api/network/info bắt buộc JWT (401 khi ẩn danh, 200 khi hợp lệ)")
    void peerAndNetworkEndpointsRequireJwt() throws Exception {
        mockMvc.perform(get("/api/peers")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/peers/" + userA.getId())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/network/info")).andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/peers").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/network/info").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("2. Hợp nhất Engine V2 cho Discovery & Matches, trả compatibilityBreakdown thật & ẩn lanIp trước khi Match")
    void discoveryAndMatchesUseV2AndRedactUnmatchedLanIp() throws Exception {
        // Cập nhật bộ câu hỏi để V2 dùng đủ 7 đặc trưng
        UpdateExtendedProfileRequest extA = new UpdateExtendedProfileRequest(
                "Alice", 23, Gender.FEMALE, "Bio >= 20 characters for test", "",
                List.of("coding", "coffee"),
                new PreferenceDto(Gender.MALE, 20, 30, RelationshipGoal.SERIOUS_DATING),
                List.of(new QuestionAnswerDto("q_weekend", 4, 3))
        );
        mockMvc.perform(put("/api/profiles/me/extended")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(extA)))
                .andExpect(status().isOk());

        // Đăng ký peer online cho Bob -> Discovery trước khi Match phải ẩn lanIp
        mockMvc.perform(post("/api/peers/register")
                        .header("Authorization", "Bearer " + jwtB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userB.getId()
                                + ",\"lanIp\":\"192.168.100.55\",\"tcpChatPort\":9101,\"tcpFilePort\":9301,\"udpPeerPort\":9201,\"wsBridgePort\":9001}"))
                .andExpect(status().isOk());

        MvcResult sugRes = mockMvc.perform(get("/api/discovery/suggestions")
                        .header("Authorization", "Bearer " + jwtA)
                        .param("interest", "Lập trình"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode sugArr = objectMapper.readTree(sugRes.getResponse().getContentAsString());
        assertEquals(1, sugArr.size(), "Tìm kiếm tiếng Việt 'Lập trình' phải khớp mã 'coding' của Bob");
        JsonNode bobSug = sugArr.get(0);
        assertEquals(userB.getId(), bobSug.get("userId").asLong());
        assertTrue(bobSug.hasNonNull("compatibilityBreakdown"), "Phải trả compatibilityBreakdown thật từ V2");
        assertTrue(bobSug.get("compatibilityBreakdown").has("questionnaire"));
        assertTrue(bobSug.get("peerNode").get("online").asBoolean());
        assertTrue(bobSug.get("peerNode").get("lanIp").isNull(), "Chưa Match không được lộ lanIp thật");
        assertEquals(0, bobSug.get("peerNode").get("tcpChatPort").asInt());

        // Sau khi Match: /api/matches trả compatibilityBreakdown thật và endpoint P2P của đối phương
        matchingAppService.swipe(userA.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userB.getId(), true));
        matchingAppService.swipe(userB.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userA.getId(), true));

        MvcResult matchRes = mockMvc.perform(get("/api/matches").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode matchArr = objectMapper.readTree(matchRes.getResponse().getContentAsString());
        assertEquals(1, matchArr.size());
        JsonNode partnerProfile = matchArr.get(0).get("partnerProfile");
        assertTrue(partnerProfile.hasNonNull("compatibilityBreakdown"));
        assertEquals("192.168.100.55", partnerProfile.get("peerNode").get("lanIp").asText());
    }

    @Test
    @DisplayName("3. /api/swipes/reset chỉ xóa SKIP, giữ nguyên MatchRecord và lịch sử Chat")
    void resetSwipesPreservesMatchesAndChatHistory() throws Exception {
        matchingAppService.swipe(userA.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userB.getId(), true));
        matchingAppService.swipe(userB.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userA.getId(), true));
        matchingAppService.swipe(userA.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userC.getId(), false));

        // Đồng bộ 1 tin nhắn giữa A và B
        SyncMessageItem msg = new SyncMessageItem(
                UUID.randomUUID().toString(), userB.getId(), null, 1,
                "Tin nhắn quan trọng", null, null, null, null, System.currentTimeMillis()
        );
        mockMvc.perform(post("/api/chat/sync")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatSyncUploadRequest(List.of(msg)))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/swipes/reset").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk());

        assertEquals(1, matchRecordRepository.findAllByUserId(userA.getId()).size(), "Không được xóa Match đang có");
        Integer msgCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages", Integer.class);
        assertEquals(1, msgCount, "Không được xóa lịch sử tin nhắn khi làm mới lượt bỏ qua");
        assertTrue(swipeRepository.findBySwiperIdAndTargetId(userA.getId(), userC.getId()).isEmpty(),
                "Lượt SKIP với Charlie phải được xóa để xem lại");
        assertTrue(swipeRepository.findBySwiperIdAndTargetId(userA.getId(), userB.getId()).isPresent(),
                "Lượt LIKE của Match hiện tại phải được giữ nguyên");
    }

    @Test
    @DisplayName("4. Cập nhật hồ sơ mở rộng xóa các daily_picks PENDING trong ngày để sinh lại đúng tiêu chí")
    void updatingExtendedProfileInvalidatesPendingDailyPicks() throws Exception {
        TodayRecommendationsResponse initial = dailyService.getTodayRecommendations(userA.getId());
        assertFalse(initial.picks().isEmpty());
        assertEquals("PENDING", initial.picks().get(0).status());

        UpdateExtendedProfileRequest updateReq = new UpdateExtendedProfileRequest(
                "Alice Updated", 23, Gender.FEMALE, "Ho so moi day du 20 ky tu", "",
                List.of("coding", "coffee"),
                new PreferenceDto(Gender.MALE, 21, 24, RelationshipGoal.LONG_TERM),
                List.of(new QuestionAnswerDto("q_weekend", 5, 3))
        );
        mockMvc.perform(put("/api/profiles/me/extended")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk());

        assertTrue(dailyPickRepository.findByUserIdAndPickDateOrderByRankOrderAsc(userA.getId(), LocalDate.now()).isEmpty(),
                "Các daily_picks đang PENDING phải được dọn để sinh lại theo hồ sơ mới");

        TodayRecommendationsResponse refreshed = dailyService.getTodayRecommendations(userA.getId());
        assertTrue(refreshed.picks().stream().noneMatch(c -> c.candidateUserId().equals(userC.getId())),
                "Charlie (25 tuổi) ngoài khoảng 21..24 không còn xuất hiện trong Daily Picks mới");
    }

    @Test
    @DisplayName("5. Hai luồng swipe đồng thời (A->B và B->A) khóa cặp user chuẩn hóa -> tạo đúng 1 MatchRecord")
    void concurrentMutualSwipesCreateExactlyOneMatchWithoutLostMatch() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Callable<Boolean> taskA = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return matchingAppService.swipe(userA.getId(),
                    new com.matching.server.dto.SwipeDtos.SwipeRequest(userB.getId(), true)).matched();
        };
        Callable<Boolean> taskB = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return matchingAppService.swipe(userB.getId(),
                    new com.matching.server.dto.SwipeDtos.SwipeRequest(userA.getId(), true)).matched();
        };

        Future<Boolean> fA = pool.submit(taskA);
        Future<Boolean> fB = pool.submit(taskB);
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();

        boolean mA = fA.get(10, TimeUnit.SECONDS);
        boolean mB = fB.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertTrue(mA || mB, "Ít nhất một phía phải nhận được kết quả matched=true (0 Lost Match)");
        assertEquals(1, matchRecordRepository.count(), "Chỉ được tồn tại đúng 1 MatchRecord giữa A và B");
    }

    @Test
    @DisplayName("6. WebSocketStompConfig interceptor chặn CONNECT vô danh, SUBSCRIBE chéo user và SEND trực tiếp tới /topic/**")
    void stompSecurityInterceptorBlocksEavesdroppingAndSpoofing() {
        ChannelInterceptor interceptor = webSocketStompConfig.createSecurityChannelInterceptor();
        MessageChannel dummyChannel = mock(MessageChannel.class);

        // 1) CONNECT không có JWT -> bị từ chối
        StompHeaderAccessor unauthConnect = StompHeaderAccessor.create(StompCommand.CONNECT);
        Message<?> unauthMsg = MessageBuilder.createMessage(new byte[0], unauthConnect.getMessageHeaders());
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(unauthMsg, dummyChannel));

        // 2) CONNECT có JWT hợp lệ của User A -> được chấp nhận và gán Principal
        StompHeaderAccessor validConnect = StompHeaderAccessor.create(StompCommand.CONNECT);
        validConnect.addNativeHeader("Authorization", "Bearer " + jwtA);
        validConnect.setSessionAttributes(new HashMap<>());
        validConnect.setLeaveMutable(true);
        Message<?> validConnectMsg = MessageBuilder.createMessage(new byte[0], validConnect.getMessageHeaders());
        Message<?> accepted = interceptor.preSend(validConnectMsg, dummyChannel);
        assertNotNull(accepted);

        // 3) SUBSCRIBE hợp lệ: kênh riêng của A, /topic/peers, và /topic/connect/queue-update
        for (String okDest : List.of(
                "/topic/chat-events/" + userA.getId(),
                "/topic/matches/" + userA.getId(),
                "/topic/connect/" + userA.getId(),
                "/topic/peers",
                "/topic/connect/queue-update"
        )) {
            StompHeaderAccessor subOk = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            subOk.setUser(new UsernamePasswordAuthenticationToken(String.valueOf(userA.getId()), null, List.of()));
            subOk.setDestination(okDest);
            assertDoesNotThrow(() -> interceptor.preSend(
                    MessageBuilder.createMessage(new byte[0], subOk.getMessageHeaders()), dummyChannel));
        }

        // 4) SUBSCRIBE nghe lén kênh của User B -> bị chặn
        for (String evilDest : List.of(
                "/topic/chat-events/" + userB.getId(),
                "/topic/matches/" + userB.getId(),
                "/topic/connect/" + userB.getId()
        )) {
            StompHeaderAccessor subEvil = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            subEvil.setUser(new UsernamePasswordAuthenticationToken(String.valueOf(userA.getId()), null, List.of()));
            subEvil.setDestination(evilDest);
            assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(
                    MessageBuilder.createMessage(new byte[0], subEvil.getMessageHeaders()), dummyChannel));
        }

        // 5) SEND thẳng vào /topic/** -> bị chặn; SEND vào /app/** -> hợp lệ
        StompHeaderAccessor sendTopic = StompHeaderAccessor.create(StompCommand.SEND);
        sendTopic.setUser(new UsernamePasswordAuthenticationToken(String.valueOf(userA.getId()), null, List.of()));
        sendTopic.setDestination("/topic/chat-events/" + userB.getId());
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], sendTopic.getMessageHeaders()), dummyChannel));

        StompHeaderAccessor sendApp = StompHeaderAccessor.create(StompCommand.SEND);
        sendApp.setUser(new UsernamePasswordAuthenticationToken(String.valueOf(userA.getId()), null, List.of()));
        sendApp.setDestination("/app/chat/typing");
        assertDoesNotThrow(() -> interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], sendApp.getMessageHeaders()), dummyChannel));
    }
}
