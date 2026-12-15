package com.matching.server.chat;

import com.matching.server.chat.ChatAuthorizationService.ConversationRow;
import com.matching.server.chat.ChatDtos.*;
import com.matching.server.entity.Profile;
import com.matching.server.repository.ProfileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Đọc lịch sử bằng phân trang KEYSET (cấm OFFSET), kéo tin OFFLINE theo mốc since,
 * cập nhật dấu đã giao/đã đọc theo watermark (không COUNT(*) trên messages),
 * và xóa ngay hội thoại/media khi hủy match hoặc xóa tài khoản.
 */
@Service
public class ChatHistoryAndSyncService {

    private static final Logger log = LoggerFactory.getLogger(ChatHistoryAndSyncService.class);

    private final JdbcTemplate jdbcTemplate;
    private final ChatProperties chatProperties;
    private final ChatAuthorizationService authorizationService;
    private final ChatMediaService mediaService;
    private final ProfileRepository profileRepository;
    private final SimpMessagingTemplate messagingTemplate;

    public ChatHistoryAndSyncService(
            JdbcTemplate jdbcTemplate,
            ChatProperties chatProperties,
            ChatAuthorizationService authorizationService,
            ChatMediaService mediaService,
            ProfileRepository profileRepository,
            SimpMessagingTemplate messagingTemplate
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.chatProperties = chatProperties;
        this.authorizationService = authorizationService;
        this.mediaService = mediaService;
        this.profileRepository = profileRepository;
        this.messagingTemplate = messagingTemplate;
    }

    @Transactional(readOnly = true)
    public List<ConversationSummaryDto> listConversations(Long userId) {
        Set<Long> blockedIds = authorizationService.getBlockedPartnerIds(userId);
        List<ConversationRow> rows = jdbcTemplate.query(
                "SELECT id, user_a, user_b, last_message_id, last_message_at, "
                        + "last_read_a, last_read_b, delivered_a, delivered_b, unread_count_a, unread_count_b "
                        + "FROM conversations WHERE user_a = ? OR user_b = ? "
                        + "ORDER BY last_message_at DESC, id DESC",
                (rs, i) -> ChatAuthorizationService.mapRow(rs),
                userId, userId
        );

        List<ConversationRow> visible = rows.stream()
                .filter(r -> !blockedIds.contains(r.partnerOf(userId)))
                .toList();

        if (visible.isEmpty()) {
            return Collections.emptyList();
        }

        Set<Long> partnerIds = visible.stream()
                .map(r -> r.partnerOf(userId))
                .collect(Collectors.toSet());
        Map<Long, Profile> profilesByUserId = profileRepository.findAllByUserIdIn(partnerIds).stream()
                .collect(Collectors.toMap(p -> p.getUser().getId(), p -> p, (a, b) -> a));

        List<ConversationSummaryDto> result = new ArrayList<>(visible.size());
        for (ConversationRow r : visible) {
            long partnerId = r.partnerOf(userId);
            Profile p = profilesByUserId.get(partnerId);
            boolean isA = r.isUserA(userId);
            result.add(new ConversationSummaryDto(
                    r.id(),
                    partnerId,
                    p != null ? p.getUser().getUsername() : ("user-" + partnerId),
                    p != null ? p.getDisplayName() : ("Người dùng #" + partnerId),
                    p != null ? p.getAge() : null,
                    p != null ? p.getAvatarUrl() : null,
                    r.lastMessageId(),
                    r.lastMessageAtEpochMs(),
                    isA ? r.lastReadA() : r.lastReadB(),
                    isA ? r.lastReadB() : r.lastReadA(),
                    isA ? r.deliveredA() : r.deliveredB(),
                    isA ? r.deliveredB() : r.deliveredA(),
                    isA ? r.unreadCountA() : r.unreadCountB()
            ));
        }
        return result;
    }

    /**
     * Kéo tin chưa nhận (Offline Sync) theo mốc sinceId (KEYSET: m.id > sinceId).
     * Lọc bỏ tuyệt đối tin từ người bị chặn 2 chiều và tin chưa giao đã quá hạn TTL.
     * Đồng thời trả kèm thông báo các tin do userId gửi đã quá hạn TTL mà bên nhận chưa từng nhận.
     */
    @Transactional
    public ChatSyncPullResponse pullOfflineSync(Long userId, Long sinceId, Integer requestedLimit) {
        long cursor = sinceId != null && sinceId > 0 ? sinceId : 0L;
        int defaultLimit = Math.max(1, chatProperties.getSync().getOfflinePullDefaultLimit());
        int maxLimit = Math.max(defaultLimit, chatProperties.getSync().getOfflinePullMaxLimit());
        int limit = requestedLimit != null && requestedLimit > 0
                ? Math.min(requestedLimit, maxLimit)
                : defaultLimit;

        Set<Long> blockedIds = authorizationService.getBlockedPartnerIds(userId);

        // Lấy các bản tin còn hiệu lực (chưa quá TTL nếu chưa được delivered, hoặc đã được delivered trước đó)
        List<ChatMessageDto> fetched = jdbcTemplate.query(
                "SELECT m.id, m.conversation_id, m.sender_id, m.client_msg_id, m.type, m.body, "
                        + "m.media_ref, m.media_size, m.media_mime, m.media_sha256, m.sent_at, m.created_at, "
                        + "c.user_a, c.user_b "
                        + "FROM messages m "
                        + "JOIN conversations c ON c.id = m.conversation_id "
                        + "WHERE (c.user_a = ? OR c.user_b = ?) "
                        + "  AND m.id > ? "
                        + "  AND (m.sender_id = ? "
                        + "       OR m.expires_at IS NULL "
                        + "       OR m.expires_at > NOW(3) "
                        + "       OR (CASE WHEN c.user_a = ? THEN c.delivered_a ELSE c.delivered_b END) >= m.id) "
                        + "ORDER BY m.id ASC LIMIT ?",
                (rs, i) -> mapMessageWithPartner(rs, userId),
                userId, userId, cursor, userId, userId, limit + 1
        );

        boolean hasMore = fetched.size() > limit;
        List<ChatMessageDto> page = hasMore ? new ArrayList<>(fetched.subList(0, limit)) : new ArrayList<>(fetched);

        long nextSince = cursor;
        for (ChatMessageDto msg : page) {
            if (msg.id() > nextSince) {
                nextSince = msg.id();
            }
        }

        // Lọc bỏ tin thuộc hội thoại bị chặn hai chiều
        List<ChatMessageDto> safeMessages = page.stream()
                .filter(m -> !blockedIds.contains(m.partnerUserId()))
                .toList();

        // Lấy thông báo các tin gửi bởi userId đã quá hạn TTL chưa giao tới đối phương
        List<ExpiredMessageNoticeDto> expiredNotices = findExpiredUndeliveredForSender(userId, blockedIds);

        return new ChatSyncPullResponse(safeMessages, nextSince, hasMore, expiredNotices);
    }

    private List<ExpiredMessageNoticeDto> findExpiredUndeliveredForSender(Long senderId, Set<Long> blockedIds) {
        List<ExpiredMessageNoticeDto> notices = jdbcTemplate.query(
                "SELECT m.id, m.conversation_id, m.client_msg_id, m.sent_at, m.expires_at, "
                        + "CASE WHEN c.user_a = ? THEN c.user_b ELSE c.user_a END AS recipient_id "
                        + "FROM messages m "
                        + "JOIN conversations c ON c.id = m.conversation_id "
                        + "WHERE m.sender_id = ? "
                        + "  AND m.expires_at IS NOT NULL "
                        + "  AND m.expires_at <= NOW(3) "
                        + "  AND (CASE WHEN c.user_a = ? THEN c.delivered_b ELSE c.delivered_a END) < m.id "
                        + "ORDER BY m.id ASC LIMIT 100",
                (rs, i) -> new ExpiredMessageNoticeDto(
                        rs.getLong("id"),
                        rs.getLong("conversation_id"),
                        rs.getLong("recipient_id"),
                        UuidBinaryUtil.fromBytes(rs.getBytes("client_msg_id")),
                        rs.getTimestamp("sent_at").getTime(),
                        rs.getTimestamp("expires_at").getTime()
                ),
                senderId, senderId, senderId
        );

        return notices.stream()
                .filter(n -> !blockedIds.contains(n.recipientUserId()))
                .toList();
    }

    /**
     * ACK mốc đã giao (delivered) và/hoặc mốc đã đọc (last_read) theo watermark.
     * Chưa đọc tính bằng cột unread_count_*, tuyệt đối không COUNT(*) trên bảng messages.
     */
    @Transactional
    public SyncAckResponse ackSyncWatermarks(Long userId, SyncAckRequest request) {
        ConversationRow conv = authorizationService.loadAndAuthorizeConversation(userId, request.conversationId());
        boolean isA = conv.isUserA(userId);

        long reqDelivered = request.deliveredMessageId() != null ? Math.max(0L, request.deliveredMessageId()) : 0L;
        long reqRead = request.readMessageId() != null ? Math.max(0L, request.readMessageId()) : 0L;
        long effectiveDelivered = Math.max(reqDelivered, reqRead);

        if (isA) {
            jdbcTemplate.update(
                    "UPDATE conversations SET "
                            + "delivered_a = GREATEST(delivered_a, ?), "
                            + "last_read_a = GREATEST(last_read_a, ?), "
                            + "unread_count_a = CASE WHEN ? > 0 AND (last_message_id IS NULL OR GREATEST(last_read_a, ?) >= last_message_id) THEN 0 ELSE unread_count_a END, "
                            + "updated_at = NOW(3) "
                            + "WHERE id = ?",
                    effectiveDelivered, reqRead, reqRead, reqRead, conv.id()
            );
        } else {
            jdbcTemplate.update(
                    "UPDATE conversations SET "
                            + "delivered_b = GREATEST(delivered_b, ?), "
                            + "last_read_b = GREATEST(last_read_b, ?), "
                            + "unread_count_b = CASE WHEN ? > 0 AND (last_message_id IS NULL OR GREATEST(last_read_b, ?) >= last_message_id) THEN 0 ELSE unread_count_b END, "
                            + "updated_at = NOW(3) "
                            + "WHERE id = ?",
                    effectiveDelivered, reqRead, reqRead, reqRead, conv.id()
            );
        }

        ConversationRow updated = authorizationService.findConversationById(conv.id()).orElse(conv);
        long newReadWatermark = isA ? updated.lastReadA() : updated.lastReadB();
        long prevReadWatermark = isA ? conv.lastReadA() : conv.lastReadB();
        if (reqRead > 0 && newReadWatermark > prevReadWatermark) {
            try {
                long partnerId = conv.partnerOf(userId);
                Map<String, Object> readEvt = new LinkedHashMap<>();
                readEvt.put("eventType", "CHAT_READ_RECEIPT");
                readEvt.put("conversationId", updated.id());
                readEvt.put("readerUserId", userId);
                readEvt.put("lastReadServerId", newReadWatermark);
                messagingTemplate.convertAndSend("/topic/chat-events/" + partnerId, readEvt);
            } catch (Exception ignored) {}
        }

        return new SyncAckResponse(
                updated.id(),
                isA ? updated.deliveredA() : updated.deliveredB(),
                newReadWatermark,
                isA ? updated.unreadCountA() : updated.unreadCountB()
        );
    }

    /**
     * Đọc lịch sử hội thoại bằng PHÂN TRANG KEYSET (WHERE conversation_id = ? AND id < ? ORDER BY id DESC LIMIT ?).
     * CẤM OFFSET để bảo đảm p95 ổn định O(log N) ở độ sâu hàng triệu bản ghi.
     */
    @Transactional(readOnly = true)
    public KeysetHistoryResponse getConversationHistoryKeyset(
            Long userId,
            Long conversationId,
            Long beforeId,
            Integer requestedLimit
    ) {
        ConversationRow conv = authorizationService.loadAndAuthorizeConversation(userId, conversationId);
        int defaultLimit = Math.max(1, chatProperties.getSync().getHistoryDefaultLimit());
        int maxLimit = Math.max(defaultLimit, chatProperties.getSync().getHistoryMaxLimit());
        int limit = requestedLimit != null && requestedLimit > 0
                ? Math.min(requestedLimit, maxLimit)
                : defaultLimit;

        long partnerId = conv.partnerOf(userId);
        boolean isA = conv.isUserA(userId);

        List<ChatMessageDto> descRows;
        if (beforeId != null && beforeId > 0) {
            descRows = jdbcTemplate.query(
                    "SELECT id, conversation_id, sender_id, client_msg_id, type, body, "
                            + "media_ref, media_size, media_mime, media_sha256, sent_at, created_at "
                            + "FROM messages FORCE INDEX (idx_messages_conv_id) "
                            + "WHERE conversation_id = ? AND id < ? "
                            + "ORDER BY id DESC LIMIT ?",
                    (rs, i) -> mapMessageDirect(rs, partnerId),
                    conversationId, beforeId, limit + 1
            );
        } else {
            descRows = jdbcTemplate.query(
                    "SELECT id, conversation_id, sender_id, client_msg_id, type, body, "
                            + "media_ref, media_size, media_mime, media_sha256, sent_at, created_at "
                            + "FROM messages FORCE INDEX (idx_messages_conv_id) "
                            + "WHERE conversation_id = ? "
                            + "ORDER BY id DESC LIMIT ?",
                    (rs, i) -> mapMessageDirect(rs, partnerId),
                    conversationId, limit + 1
            );
        }

        boolean hasMore = descRows.size() > limit;
        List<ChatMessageDto> page = hasMore
                ? new ArrayList<>(descRows.subList(0, limit))
                : new ArrayList<>(descRows);

        // Đảo về thứ tự thời gian tăng dần (cũ -> mới) cho khung chat
        Collections.reverse(page);
        Long nextBeforeId = page.isEmpty() ? null : page.get(0).id();

        return new KeysetHistoryResponse(
                conv.id(),
                partnerId,
                page,
                nextBeforeId,
                hasMore,
                isA ? conv.lastReadA() : conv.lastReadB(),
                isA ? conv.lastReadB() : conv.lastReadA(),
                isA ? conv.deliveredA() : conv.deliveredB(),
                isA ? conv.deliveredB() : conv.deliveredA(),
                isA ? conv.unreadCountA() : conv.unreadCountB()
        );
    }

    /**
     * Xóa ngay hội thoại, toàn bộ tin nhắn và tệp media vật lý khi hủy Match.
     */
    @Transactional
    public void purgeConversationByPair(Long user1, Long user2) {
        if (user1 == null || user2 == null) return;
        Optional<ConversationRow> convOpt = authorizationService.findConversationByPair(user1, user2);
        if (convOpt.isEmpty()) return;

        long convId = convOpt.get().id();
        long mediaDeleted = mediaService.deletePhysicalMediaForConversation(convId);
        // Xóa theo lô nhỏ trước khi xóa conversation để tránh giữ khóa lâu nếu hội thoại rất lớn
        int batchSize = Math.max(500, chatProperties.getRetention().getBatchDeleteSize());
        int totalDeleted = 0;
        while (true) {
            int deleted = jdbcTemplate.update(
                    "DELETE FROM messages WHERE conversation_id = ? ORDER BY id ASC LIMIT ?",
                    convId, batchSize
            );
            totalDeleted += deleted;
            if (deleted < batchSize) break;
        }
        jdbcTemplate.update("DELETE FROM chat_media WHERE conversation_id = ?", convId);
        jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", convId);
        log.info("[ChatPurge] Đã xóa ngay hội thoại convId={} (messages={}, mediaFiles={})", convId, totalDeleted, mediaDeleted);
    }

    /**
     * Xóa ngay toàn bộ hội thoại, tin nhắn và tệp media vật lý khi xóa tài khoản.
     */
    @Transactional
    public void purgeAllChatsForUser(Long userId) {
        if (userId == null) return;
        long mediaDeleted = mediaService.deletePhysicalMediaForUser(userId);
        List<Long> convIds = jdbcTemplate.query(
                "SELECT id FROM conversations WHERE user_a = ? OR user_b = ?",
                (rs, i) -> rs.getLong("id"),
                userId, userId
        );
        int batchSize = Math.max(500, chatProperties.getRetention().getBatchDeleteSize());
        for (Long convId : convIds) {
            while (true) {
                int deleted = jdbcTemplate.update(
                        "DELETE FROM messages WHERE conversation_id = ? ORDER BY id ASC LIMIT ?",
                        convId, batchSize
                );
                if (deleted < batchSize) break;
            }
            jdbcTemplate.update("DELETE FROM chat_media WHERE conversation_id = ?", convId);
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", convId);
        }
        log.info("[ChatPurge] Đã xóa sạch toàn bộ dữ liệu chat cho userId={} (conversations={}, mediaFiles={})",
                userId, convIds.size(), mediaDeleted);
    }

    private ChatMessageDto mapMessageWithPartner(ResultSet rs, long viewerId) throws SQLException {
        long userA = rs.getLong("user_a");
        long userB = rs.getLong("user_b");
        long partnerId = (userA == viewerId) ? userB : userA;
        return mapMessageDirect(rs, partnerId);
    }

    private ChatMessageDto mapMessageDirect(ResultSet rs, long partnerId) throws SQLException {
        long rawSize = rs.getLong("media_size");
        Long mediaSize = rs.wasNull() ? null : rawSize;
        Timestamp sentTs = rs.getTimestamp("sent_at");
        Timestamp createdTs = rs.getTimestamp("created_at");
        return new ChatMessageDto(
                rs.getLong("id"),
                rs.getLong("conversation_id"),
                rs.getLong("sender_id"),
                partnerId,
                UuidBinaryUtil.fromBytes(rs.getBytes("client_msg_id")),
                rs.getInt("type"),
                rs.getString("body"),
                rs.getString("media_ref"),
                mediaSize,
                rs.getString("media_mime"),
                rs.getString("media_sha256"),
                sentTs != null ? sentTs.getTime() : 0L,
                createdTs != null ? createdTs.toInstant() : Instant.now()
        );
    }
}
