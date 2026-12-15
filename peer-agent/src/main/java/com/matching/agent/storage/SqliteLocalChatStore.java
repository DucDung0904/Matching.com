package com.matching.agent.storage;

import java.io.Closeable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

/**
 * LOCAL-FIRST STORE (SQLite) của Peer Agent cho từng người dùng:
 * - Lưu bền vững lịch sử chat cá nhân, hàng đợi OUTBOX (ghi trước khi gửi P2P),
 *   trạng thái P2P ACK, trạng thái đồng bộ lô lên server (UNSYNCED / SYNCED / EXPIRED)
 *   và các mốc watermark đọc/giao (không COUNT(*) trên tin nhắn).
 * - Bật WAL mode để đọc/ghi nhanh và chịu sập tiến trình (crash-safe) không mất tin nhắn.
 * - TUYỆT ĐỐI KHÔNG ghi nội dung tin nhắn ra log.
 */
public class SqliteLocalChatStore implements Closeable {

    public record LocalMessageRecord(
            String clientMsgId,
            Long serverId,
            Long conversationId,
            long partnerUserId,
            long senderUserId,
            int msgType,
            String body,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAt,
            String p2pState,
            String syncState,
            int retryCount,
            long nextRetryAt,
            String targetIpHint,
            int targetPortHint
    ) {
        public Map<String, Object> toUiMap(long viewerUserId) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("clientMsgId", clientMsgId);
            m.put("messageId", clientMsgId);
            m.put("serverId", serverId);
            m.put("conversationId", conversationId);
            m.put("partnerUserId", partnerUserId);
            m.put("senderUserId", senderUserId);
            m.put("fromMe", senderUserId == viewerUserId);
            m.put("type", msgType);
            m.put("content", body);
            m.put("mediaRef", mediaRef);
            m.put("mediaSize", mediaSize);
            m.put("mediaMime", mediaMime);
            m.put("mediaSha256", mediaSha256);
            m.put("sentAt", sentAt);
            m.put("p2pState", p2pState);
            m.put("syncState", syncState);
            return m;
        }
    }

    public record LocalHistoryPage(
            List<LocalMessageRecord> messages,
            boolean hasMoreLocal,
            Long oldestSentAt,
            Long oldestServerId
    ) {}

    private final Path dbPath;
    private Connection connection;

    public SqliteLocalChatStore(Path dbPath) {
        this.dbPath = dbPath;
    }

    public synchronized void open() throws SQLException {
        if (connection != null && !connection.isClosed()) {
            return;
        }
        try {
            if (dbPath.getParent() != null) {
                Files.createDirectories(dbPath.getParent());
            }
        } catch (Exception e) {
            throw new SQLException("Không tạo được thư mục lưu SQLite: " + dbPath.getParent(), e);
        }

        String jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
        connection = DriverManager.getConnection(jdbcUrl);

        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=NORMAL");
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS local_messages (
                        client_msg_id TEXT PRIMARY KEY,
                        server_id INTEGER NULL,
                        conversation_id INTEGER NULL,
                        partner_user_id INTEGER NOT NULL,
                        sender_user_id INTEGER NOT NULL,
                        msg_type INTEGER NOT NULL DEFAULT 1,
                        body TEXT NOT NULL,
                        media_ref TEXT NULL,
                        media_size INTEGER NULL,
                        media_mime TEXT NULL,
                        media_sha256 TEXT NULL,
                        sent_at INTEGER NOT NULL,
                        p2p_state TEXT NOT NULL,
                        sync_state TEXT NOT NULL,
                        retry_count INTEGER NOT NULL DEFAULT 0,
                        next_retry_at INTEGER NOT NULL DEFAULT 0,
                        target_ip_hint TEXT NULL,
                        target_port_hint INTEGER NOT NULL DEFAULT 0,
                        created_at INTEGER NOT NULL
                    )
                    """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_lm_partner_time ON local_messages(partner_user_id, sent_at DESC, client_msg_id DESC)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_lm_unsynced ON local_messages(sync_state, sender_user_id, sent_at ASC)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_lm_outbox ON local_messages(p2p_state, next_retry_at ASC)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS local_meta (
                        meta_key TEXT PRIMARY KEY,
                        meta_val TEXT NOT NULL
                    )
                    """);
        }
    }

    /**
     * OUTBOX-FIRST: ghi tin nhắn gửi đi vào SQLite TRƯỚC khi mở/ghi socket TCP P2P.
     */
    public synchronized boolean insertOutgoingOutbox(
            String clientMsgId,
            Long conversationId,
            long partnerUserId,
            long senderUserId,
            int msgType,
            String body,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAt,
            String targetIpHint,
            int targetPortHint
    ) {
        ensureOpenQuietly();
        String sql = """
                INSERT OR IGNORE INTO local_messages (
                    client_msg_id, server_id, conversation_id, partner_user_id, sender_user_id,
                    msg_type, body, media_ref, media_size, media_mime, media_sha256,
                    sent_at, p2p_state, sync_state, retry_count, next_retry_at,
                    target_ip_hint, target_port_hint, created_at
                ) VALUES (?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 'UNSYNCED', 0, 0, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, clientMsgId);
            setNullableLong(ps, 2, conversationId);
            ps.setLong(3, partnerUserId);
            ps.setLong(4, senderUserId);
            ps.setInt(5, msgType);
            ps.setString(6, body != null ? body : "");
            ps.setString(7, mediaRef);
            setNullableLong(ps, 8, mediaSize);
            ps.setString(9, mediaMime);
            ps.setString(10, mediaSha256);
            ps.setLong(11, sentAt);
            ps.setString(12, targetIpHint);
            ps.setInt(13, targetPortHint);
            ps.setLong(14, System.currentTimeMillis());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Lỗi ghi tin nhắn vào Outbox SQLite: " + e.getMessage(), e);
        }
    }

    /**
     * Bên nhận lưu tin P2P cục bộ (idempotent theo client_msg_id).
     * Đánh dấu sync_state='SYNCED' vì theo kiến trúc CHỈ người GỬI mới đồng bộ tin của mình lên server.
     */
    public synchronized boolean upsertIncomingP2P(
            String clientMsgId,
            Long conversationId,
            long senderUserId,
            int msgType,
            String body,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAt
    ) {
        ensureOpenQuietly();
        String sql = """
                INSERT OR IGNORE INTO local_messages (
                    client_msg_id, server_id, conversation_id, partner_user_id, sender_user_id,
                    msg_type, body, media_ref, media_size, media_mime, media_sha256,
                    sent_at, p2p_state, sync_state, retry_count, next_retry_at,
                    target_ip_hint, target_port_hint, created_at
                ) VALUES (?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'RECEIVED', 'SYNCED', 0, 0, NULL, 0, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, clientMsgId);
            setNullableLong(ps, 2, conversationId);
            ps.setLong(3, senderUserId); // partnerUserId của bên nhận chính là senderUserId
            ps.setLong(4, senderUserId);
            ps.setInt(5, msgType);
            ps.setString(6, body != null ? body : "");
            ps.setString(7, mediaRef);
            setNullableLong(ps, 8, mediaSize);
            ps.setString(9, mediaMime);
            ps.setString(10, mediaSha256);
            ps.setLong(11, sentAt);
            ps.setLong(12, System.currentTimeMillis());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Lỗi lưu tin nhắn P2P đến vào SQLite: " + e.getMessage(), e);
        }
    }

    /**
     * Lưu tin nhắn kéo về từ Server (GET /api/chat/sync hoặc lịch sử keyset).
     * Trả về true nếu đây là tin nhắn mới hoàn toàn chưa từng có trong kho cục bộ.
     */
    public synchronized boolean upsertFromServer(
            String clientMsgId,
            long serverId,
            long conversationId,
            long partnerUserId,
            long senderUserId,
            int msgType,
            String body,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAt,
            long localOwnerUserId
    ) {
        ensureOpenQuietly();
        boolean existed = existsByClientMsgId(clientMsgId);
        String p2pState = (senderUserId == localOwnerUserId) ? "DELIVERED_P2P" : "RECEIVED";
        String sql = """
                INSERT INTO local_messages (
                    client_msg_id, server_id, conversation_id, partner_user_id, sender_user_id,
                    msg_type, body, media_ref, media_size, media_mime, media_sha256,
                    sent_at, p2p_state, sync_state, retry_count, next_retry_at,
                    target_ip_hint, target_port_hint, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'SYNCED', 0, 0, NULL, 0, ?)
                ON CONFLICT(client_msg_id) DO UPDATE SET
                    server_id = COALESCE(excluded.server_id, local_messages.server_id),
                    conversation_id = COALESCE(excluded.conversation_id, local_messages.conversation_id),
                    sync_state = 'SYNCED'
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, clientMsgId);
            ps.setLong(2, serverId);
            ps.setLong(3, conversationId);
            ps.setLong(4, partnerUserId);
            ps.setLong(5, senderUserId);
            ps.setInt(6, msgType);
            ps.setString(7, body != null ? body : "");
            ps.setString(8, mediaRef);
            setNullableLong(ps, 9, mediaSize);
            ps.setString(10, mediaMime);
            ps.setString(11, mediaSha256);
            ps.setLong(12, sentAt);
            ps.setString(13, p2pState);
            ps.setLong(14, System.currentTimeMillis());
            ps.executeUpdate();
            return !existed;
        } catch (SQLException e) {
            throw new IllegalStateException("Lỗi upsert tin từ server vào SQLite: " + e.getMessage(), e);
        }
    }

    public synchronized void markP2PDelivered(String clientMsgId) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE local_messages SET p2p_state = 'DELIVERED_P2P', retry_count = 0, next_retry_at = 0 WHERE client_msg_id = ?")) {
            ps.setString(1, clientMsgId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public synchronized void markP2PQueuedWithBackoff(String clientMsgId, long baseDelayMs, long maxDelayMs) {
        ensureOpenQuietly();
        int currentRetry = 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT retry_count FROM local_messages WHERE client_msg_id = ?")) {
            ps.setString(1, clientMsgId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) currentRetry = rs.getInt(1);
            }
        } catch (SQLException ignored) {}

        int nextRetry = currentRetry + 1;
        long factor = 1L << Math.min(nextRetry - 1, 6);
        long delayMs = Math.min(Math.max(baseDelayMs, maxDelayMs), Math.max(200L, baseDelayMs) * factor);
        long nextAt = System.currentTimeMillis() + delayMs;

        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE local_messages SET p2p_state = 'QUEUED_OFFLINE', retry_count = ?, next_retry_at = ? WHERE client_msg_id = ?")) {
            ps.setInt(1, nextRetry);
            ps.setLong(2, nextAt);
            ps.setString(3, clientMsgId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public synchronized List<LocalMessageRecord> loadDueOutboxMessages(long nowMs, int limit) {
        ensureOpenQuietly();
        String sql = """
                SELECT * FROM local_messages
                WHERE p2p_state IN ('PENDING', 'QUEUED_OFFLINE')
                  AND next_retry_at <= ?
                ORDER BY sent_at ASC LIMIT ?
                """;
        return queryList(sql, ps -> {
            ps.setLong(1, nowMs);
            ps.setInt(2, limit);
        });
    }

    public synchronized List<LocalMessageRecord> loadPendingOutboxForPartner(long partnerUserId, int limit) {
        ensureOpenQuietly();
        String sql = """
                SELECT * FROM local_messages
                WHERE partner_user_id = ?
                  AND p2p_state IN ('PENDING', 'QUEUED_OFFLINE')
                ORDER BY sent_at ASC LIMIT ?
                """;
        return queryList(sql, ps -> {
            ps.setLong(1, partnerUserId);
            ps.setInt(2, limit);
        });
    }

    public synchronized List<LocalMessageRecord> loadUnsyncedOutgoing(long senderUserId, int limit) {
        ensureOpenQuietly();
        String sql = """
                SELECT * FROM local_messages
                WHERE sync_state = 'UNSYNCED'
                  AND sender_user_id = ?
                ORDER BY sent_at ASC LIMIT ?
                """;
        return queryList(sql, ps -> {
            ps.setLong(1, senderUserId);
            ps.setInt(2, limit);
        });
    }

    public synchronized int countUnsyncedOutgoing(long senderUserId) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM local_messages WHERE sync_state = 'UNSYNCED' AND sender_user_id = ?")) {
            ps.setLong(1, senderUserId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }

    public synchronized void markServerSynced(String clientMsgId, long serverId, long conversationId) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE local_messages SET sync_state = 'SYNCED', server_id = ?, conversation_id = ? WHERE client_msg_id = ?")) {
            ps.setLong(1, serverId);
            ps.setLong(2, conversationId);
            ps.setString(3, clientMsgId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public synchronized void markSyncState(String clientMsgId, String syncState) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE local_messages SET sync_state = ? WHERE client_msg_id = ?")) {
            ps.setString(1, syncState);
            ps.setString(2, clientMsgId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    /**
     * Đọc lịch sử hội thoại từ kho SQLite cục bộ trước (Local-First) theo keyset sent_at.
     */
    public synchronized LocalHistoryPage loadLocalHistory(long partnerUserId, Long beforeSentAt, int limit) {
        ensureOpenQuietly();
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<LocalMessageRecord> descRows;
        if (beforeSentAt != null && beforeSentAt > 0) {
            descRows = queryList(
                    "SELECT * FROM local_messages WHERE partner_user_id = ? AND sent_at < ? ORDER BY sent_at DESC, client_msg_id DESC LIMIT ?",
                    ps -> {
                        ps.setLong(1, partnerUserId);
                        ps.setLong(2, beforeSentAt);
                        ps.setInt(3, safeLimit + 1);
                    }
            );
        } else {
            descRows = queryList(
                    "SELECT * FROM local_messages WHERE partner_user_id = ? ORDER BY sent_at DESC, client_msg_id DESC LIMIT ?",
                    ps -> {
                        ps.setLong(1, partnerUserId);
                        ps.setInt(2, safeLimit + 1);
                    }
            );
        }

        boolean hasMore = descRows.size() > safeLimit;
        List<LocalMessageRecord> page = hasMore
                ? new ArrayList<>(descRows.subList(0, safeLimit))
                : new ArrayList<>(descRows);
        Collections.reverse(page);

        Long oldestSentAt = page.isEmpty() ? null : page.get(0).sentAt();
        Long oldestServerId = null;
        for (LocalMessageRecord rec : page) {
            if (rec.serverId() != null) {
                oldestServerId = rec.serverId();
                break;
            }
        }
        return new LocalHistoryPage(page, hasMore, oldestSentAt, oldestServerId);
    }

    public synchronized boolean existsByClientMsgId(String clientMsgId) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT 1 FROM local_messages WHERE client_msg_id = ?")) {
            ps.setString(1, clientMsgId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            return false;
        }
    }

    public synchronized String getMeta(String key, String defaultVal) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT meta_val FROM local_meta WHERE meta_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : defaultVal;
            }
        } catch (SQLException e) {
            return defaultVal;
        }
    }

    public synchronized void putMeta(String key, String val) {
        ensureOpenQuietly();
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO local_meta (meta_key, meta_val) VALUES (?, ?) ON CONFLICT(meta_key) DO UPDATE SET meta_val = excluded.meta_val")) {
            ps.setString(1, key);
            ps.setString(2, val != null ? val : "");
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public synchronized long countAllMessages() {
        ensureOpenQuietly();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM local_messages")) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (SQLException e) {
            return 0L;
        }
    }

    public Path getDbPath() {
        return dbPath;
    }

    @FunctionalInterface
    private interface StatementBinder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private List<LocalMessageRecord> queryList(String sql, StatementBinder binder) {
        List<LocalMessageRecord> list = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRecord(rs));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Lỗi truy vấn SQLite cục bộ: " + e.getMessage(), e);
        }
        return list;
    }

    private LocalMessageRecord mapRecord(ResultSet rs) throws SQLException {
        long rawServerId = rs.getLong("server_id");
        Long serverId = rs.wasNull() ? null : rawServerId;
        long rawConvId = rs.getLong("conversation_id");
        Long convId = rs.wasNull() ? null : rawConvId;
        long rawMediaSize = rs.getLong("media_size");
        Long mediaSize = rs.wasNull() ? null : rawMediaSize;
        return new LocalMessageRecord(
                rs.getString("client_msg_id"),
                serverId,
                convId,
                rs.getLong("partner_user_id"),
                rs.getLong("sender_user_id"),
                rs.getInt("msg_type"),
                rs.getString("body"),
                rs.getString("media_ref"),
                mediaSize,
                rs.getString("media_mime"),
                rs.getString("media_sha256"),
                rs.getLong("sent_at"),
                rs.getString("p2p_state"),
                rs.getString("sync_state"),
                rs.getInt("retry_count"),
                rs.getLong("next_retry_at"),
                rs.getString("target_ip_hint"),
                rs.getInt("target_port_hint")
        );
    }

    private void setNullableLong(PreparedStatement ps, int idx, Long val) throws SQLException {
        if (val == null) {
            ps.setNull(idx, Types.BIGINT);
        } else {
            ps.setLong(idx, val);
        }
    }

    private void ensureOpenQuietly() {
        try {
            if (connection == null || connection.isClosed()) {
                open();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Không thể mở kết nối SQLite cục bộ", e);
        }
    }

    @Override
    public synchronized void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (Exception ignored) {}
            connection = null;
        }
    }
}
