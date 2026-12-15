package com.matching.server.chat;

import com.matching.server.chat.ChatExceptions.ChatForbiddenException;
import com.matching.server.entity.ConnectSession;
import com.matching.server.repository.ConnectSessionRepository;
import com.matching.server.repository.MatchRecordRepository;
import com.matching.server.repository.UserBlockRepository;
import com.matching.server.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Kiểm soát quyền truy cập hội thoại (chống IDOR) và kiểm tra chặn hai chiều.
 * - Chỉ thành viên của hội thoại mới được đọc/ghi.
 * - Cặp người dùng bị chặn hai chiều bị từ chối tuyệt đối mọi thao tác đồng bộ, lịch sử và media.
 * - Hội thoại chỉ được khởi tạo/ghi khi hai người đã Match hoặc đang có phiên Live Connect CONNECTED.
 */
@Service
public class ChatAuthorizationService {

    public record ConversationRow(
            long id,
            long userA,
            long userB,
            Long lastMessageId,
            Long lastMessageAtEpochMs,
            long lastReadA,
            long lastReadB,
            long deliveredA,
            long deliveredB,
            int unreadCountA,
            int unreadCountB
    ) {
        public boolean involves(long userId) {
            return userA == userId || userB == userId;
        }

        public long partnerOf(long userId) {
            return userA == userId ? userB : userA;
        }

        public boolean isUserA(long userId) {
            return userA == userId;
        }
    }

    private final JdbcTemplate jdbcTemplate;
    private final UserRepository userRepository;
    private final UserBlockRepository userBlockRepository;
    private final MatchRecordRepository matchRecordRepository;
    private final ConnectSessionRepository connectSessionRepository;

    public ChatAuthorizationService(
            JdbcTemplate jdbcTemplate,
            UserRepository userRepository,
            UserBlockRepository userBlockRepository,
            MatchRecordRepository matchRecordRepository,
            ConnectSessionRepository connectSessionRepository
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.userRepository = userRepository;
        this.userBlockRepository = userBlockRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.connectSessionRepository = connectSessionRepository;
    }

    public boolean isBlockedBidirectionally(Long user1, Long user2) {
        if (user1 == null || user2 == null) return true;
        Set<Long> blocked = userBlockRepository.findBlockedPartnerIdsBidirectional(user1);
        return blocked.contains(user2);
    }

    public Set<Long> getBlockedPartnerIds(Long userId) {
        return userBlockRepository.findBlockedPartnerIdsBidirectional(userId);
    }

    public void assertCanCommunicate(Long userId, Long partnerUserId) {
        if (userId == null || partnerUserId == null || Objects.equals(userId, partnerUserId)) {
            throw new ChatForbiddenException("Không thể tạo hoặc đồng bộ hội thoại với chính mình");
        }
        if (!userRepository.existsById(partnerUserId)) {
            throw new ChatForbiddenException("Người dùng đối phương không tồn tại");
        }
        if (isBlockedBidirectionally(userId, partnerUserId)) {
            throw new ChatForbiddenException("Không thể đồng bộ hoặc nhắn tin vì hai người dùng đã chặn nhau");
        }

        boolean matched = matchRecordRepository.findBetweenUsers(userId, partnerUserId).isPresent();
        if (matched) {
            return;
        }

        Optional<ConnectSession> activeSession = connectSessionRepository.findActiveSessionByUserId(userId);
        boolean activeConnectedWithPartner = activeSession.filter(cs ->
                "CONNECTED".equalsIgnoreCase(String.valueOf(cs.getStatus()))
                        && ((Objects.equals(cs.getUser1Id(), userId) && Objects.equals(cs.getUser2Id(), partnerUserId))
                        || (Objects.equals(cs.getUser2Id(), userId) && Objects.equals(cs.getUser1Id(), partnerUserId)))
        ).isPresent();

        if (!activeConnectedWithPartner) {
            throw new ChatForbiddenException("Hai người dùng chưa ghép đôi hoặc không có phiên kết nối đang hoạt động");
        }
    }

    public ConversationRow ensureAuthorizedConversation(Long userId, Long partnerUserId) {
        assertCanCommunicate(userId, partnerUserId);
        long userA = Math.min(userId, partnerUserId);
        long userB = Math.max(userId, partnerUserId);

        jdbcTemplate.update(
                "INSERT IGNORE INTO conversations (user_a, user_b, created_at, updated_at) VALUES (?, ?, NOW(3), NOW(3))",
                userA, userB
        );

        return findConversationByPair(userA, userB)
                .orElseThrow(() -> new IllegalStateException("Không thể khởi tạo hội thoại cho cặp người dùng"));
    }

    public ConversationRow loadAndAuthorizeConversation(Long userId, Long conversationId) {
        if (userId == null || conversationId == null) {
            throw new ChatForbiddenException("Yêu cầu hội thoại không hợp lệ");
        }
        ConversationRow row = findConversationById(conversationId)
                .orElseThrow(() -> new ChatForbiddenException("Không tìm thấy hội thoại hoặc bạn không có quyền truy cập"));

        if (!row.involves(userId)) {
            throw new ChatForbiddenException("Bạn không phải thành viên của hội thoại này");
        }

        long partnerId = row.partnerOf(userId);
        if (isBlockedBidirectionally(userId, partnerId)) {
            throw new ChatForbiddenException("Hội thoại đã bị khóa do một trong hai người dùng chặn nhau");
        }
        return row;
    }

    public Optional<ConversationRow> findConversationById(Long conversationId) {
        List<ConversationRow> list = jdbcTemplate.query(
                "SELECT id, user_a, user_b, last_message_id, last_message_at, "
                        + "last_read_a, last_read_b, delivered_a, delivered_b, unread_count_a, unread_count_b "
                        + "FROM conversations WHERE id = ?",
                (rs, i) -> mapRow(rs),
                conversationId
        );
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    public Optional<ConversationRow> findConversationByPair(long userA, long userB) {
        long minU = Math.min(userA, userB);
        long maxU = Math.max(userA, userB);
        List<ConversationRow> list = jdbcTemplate.query(
                "SELECT id, user_a, user_b, last_message_id, last_message_at, "
                        + "last_read_a, last_read_b, delivered_a, delivered_b, unread_count_a, unread_count_b "
                        + "FROM conversations WHERE user_a = ? AND user_b = ?",
                (rs, i) -> mapRow(rs),
                minU, maxU
        );
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    public static ConversationRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        long id = rs.getLong("id");
        long userA = rs.getLong("user_a");
        long userB = rs.getLong("user_b");
        long rawLastId = rs.getLong("last_message_id");
        Long lastMsgId = rs.wasNull() ? null : rawLastId;
        Timestamp lastTs = rs.getTimestamp("last_message_at");
        Long lastAtMs = lastTs != null ? lastTs.getTime() : null;
        return new ConversationRow(
                id,
                userA,
                userB,
                lastMsgId,
                lastAtMs,
                rs.getLong("last_read_a"),
                rs.getLong("last_read_b"),
                rs.getLong("delivered_a"),
                rs.getLong("delivered_b"),
                rs.getInt("unread_count_a"),
                rs.getInt("unread_count_b")
        );
    }
}
