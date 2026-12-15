package com.matching.server.chat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BỘ ĐO HIỆU NĂNG THỰC TẾ TRÊN SCHEMA KIỂM THỬ RIÊNG (matching_p2p_chat_bench) — KHÔNG BAO GIỜ CHẠM matching_p2p_db!
 * Chạy bằng:
 *   .\mvnw.cmd -f matching-server\pom.xml test -Dtest=ChatPerformanceBenchmarkTest -Dchat.benchmark.enabled=true -Dchat.benchmark.rows=1000000
 *
 * Nội dung đo định lượng:
 * 1. Ghi từng tin (row-by-row) vs Ghi theo lô (JdbcTemplate/PreparedStatement batch + rewriteBatchedStatements=true).
 * 2. Nạp 1.000.000 (cấu hình lên tới 5.000.000) tin nhắn tổng hợp + đo tăng trưởng dung lượng DB theo các mốc.
 * 3. Phân trang KEYSET (WHERE conversation_id=? AND id < ? ORDER BY id DESC LIMIT 30) vs OFFSET ở các độ sâu 0 / 10k / 50k / 100k / 180k + chụp EXPLAIN thật từ MariaDB.
 * 4. Đo tốc độ và thời gian khóa từng lô của Job Retention (xóa 50.000 dòng quá hạn theo lô 5.000 dòng).
 */
@EnabledIfSystemProperty(named = "chat.benchmark.enabled", matches = "true")
class ChatPerformanceBenchmarkTest {

    private static final String BENCH_SCHEMA = "matching_p2p_chat_bench";
    private static final String BASE_URL = "jdbc:mysql://127.0.0.1:3306/";
    private static final String USER = System.getenv().getOrDefault("DB_USER", "root");
    private static final String PASS = System.getenv().getOrDefault("DB_PASS", "");

    @Test
    @DisplayName("Benchmark 1.000.000 tin tổng hợp trên schema kiểm thử riêng (matching_p2p_chat_bench)")
    void runFullPerformanceBenchmark() throws Exception {
        int totalRows = Integer.parseInt(System.getProperty("chat.benchmark.rows", "1000000"));
        assertThat(totalRows).isGreaterThanOrEqualTo(100_000);

        StringBuilder md = new StringBuilder();
        md.append("# Kết quả Benchmark Thực tế trên Schema Kiểm thử `").append(BENCH_SCHEMA).append("`\n\n");
        md.append("- Tổng số tin nhắn tổng hợp nạp: **").append(String.format("%,d", totalRows)).append("**\n");

        // 1. Tạo mới hoàn toàn schema benchmark tách biệt tuyệt đối với matching_p2p_db
        try (Connection rootConn = DriverManager.getConnection(
                BASE_URL + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Ho_Chi_Minh", USER, PASS);
             Statement st = rootConn.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + BENCH_SCHEMA);
            st.execute("CREATE DATABASE " + BENCH_SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }

        String benchUrl = BASE_URL + BENCH_SCHEMA
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Ho_Chi_Minh&characterEncoding=UTF-8&rewriteBatchedStatements=true";

        try (Connection conn = DriverManager.getConnection(benchUrl, USER, PASS)) {
            createBenchSchemaTables(conn);
            seedUsersAndConversations(conn, 50);

            // 2. So sánh Ghi từng tin (Row-by-row) vs Ghi lô (batch=100, batch=1000)
            int singleSample = 3_000;
            double singleRate = benchmarkRowByRow(conn, singleSample);
            double batch100Rate = benchmarkBatchInsert(conn, 10_000, 100);
            double batch1000Rate = benchmarkBatchInsert(conn, 20_000, 1000);

            md.append("\n## 1. So sánh thông lượng Ghi từng tin vs Ghi lô (`rewriteBatchedStatements=true`)\n\n");
            md.append("| Chế độ ghi | Số tin mẫu | Thông lượng (tin/giây) | Tăng tốc so với ghi từng tin |\n");
            md.append("|---|---:|---:|---:|\n");
            md.append(String.format("| Row-by-row (`autoCommit=true` / từng lệnh) | %,d | %,.0f | 1.0x |\n", singleSample, singleRate));
            md.append(String.format("| Batch JDBC (`batchSize=100`, `INSERT IGNORE`) | %,d | %,.0f | %.1fx |\n", 10_000, batch100Rate, batch100Rate / singleRate));
            md.append(String.format("| Batch JDBC (`batchSize=1000`, `INSERT IGNORE`) | %,d | %,.0f | %.1fx |\n", 20_000, batch1000Rate, batch1000Rate / singleRate));

            // Làm sạch messages để nạp chính xác totalRows sạch
            try (Statement st = conn.createStatement()) {
                st.execute("TRUNCATE TABLE messages");
            }

            // 3. Nạp totalRows tin nhắn tổng hợp + đo tốc độ tăng dung lượng DB theo mốc
            //    Hội thoại #1 chứa 200.000 tin (để đo cuộn sâu), các hội thoại #2..#50 chia đều phần còn lại
            int heavyConvRows = Math.min(200_000, totalRows / 2);
            int[] milestones = new int[]{
                    totalRows / 10,
                    totalRows / 4,
                    totalRows / 2,
                    (totalRows * 3) / 4,
                    totalRows
            };

            md.append("\n## 2. Tăng trưởng kích thước CSDL theo số lượng tin nhắn (`information_schema.TABLES`)\n\n");
            md.append("| Mốc số tin | Thời gian nạp tích lũy (s) | Data (MB) | Index (MB) | Tổng (MB) | Bytes / tin |\n");
            md.append("|---:|---:|---:|---:|---:|---:|\n");

            long loadStartNs = System.nanoTime();
            int inserted = 0;
            int milestoneIdx = 0;
            int chunkSize = 2000;
            long baseSentMs = Instant.now().minus(120, ChronoUnit.DAYS).toEpochMilli();
            long recentBaseMs = Instant.now().minus(10, ChronoUnit.DAYS).toEpochMilli();
            int expiredTarget = 50_000;

            conn.setAutoCommit(false);
            String insertSql = "INSERT IGNORE INTO messages "
                    + "(conversation_id, sender_id, client_msg_id, type, body, sent_at, created_at) "
                    + "VALUES (?, ?, ?, 1, ?, ?, NOW(3))";
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                while (inserted < totalRows) {
                    int batchCount = Math.min(chunkSize, totalRows - inserted);
                    for (int k = 0; k < batchCount; k++) {
                        int seq = inserted + k + 1;
                        long convId = (seq <= heavyConvRows) ? 1L : (2L + (seq % 49));
                        long senderId = (seq % 2 == 0) ? 1L : (convId + 1L);
                        // 50.000 tin đầu có sent_at > 90 ngày để đo job Retention
                        long sentMs = (seq <= expiredTarget)
                                ? (baseSentMs + seq * 10L)
                                : (recentBaseMs + seq * 10L);

                        ps.setLong(1, convId);
                        ps.setLong(2, senderId);
                        ps.setBytes(3, fastUuidBytes(seq));
                        ps.setString(4, "Synthetic benchmark payload message number " + seq + " for matching.com P2P load test");
                        ps.setTimestamp(5, new Timestamp(sentMs));
                        ps.addBatch();
                    }
                    ps.executeBatch();
                    conn.commit();
                    inserted += batchCount;

                    if (milestoneIdx < milestones.length && inserted >= milestones[milestoneIdx]) {
                        double elapsedSec = (System.nanoTime() - loadStartNs) / 1_000_000_000.0;
                        double[] sizes = measureTableSizesMb(conn);
                        double totalMb = sizes[0] + sizes[1];
                        double bytesPerRow = (totalMb * 1024.0 * 1024.0) / inserted;
                        md.append(String.format("| %,d | %.2f | %.2f | %.2f | %.2f | %.1f |\n",
                                inserted, elapsedSec, sizes[0], sizes[1], totalMb, bytesPerRow));
                        milestoneIdx++;
                    }
                }
            }
            conn.setAutoCommit(true);

            // Chạy ANALYZE TABLE để trình tối ưu hóa MariaDB cập nhật thống kê chỉ mục chính xác
            try (Statement st = conn.createStatement()) {
                st.execute("ANALYZE TABLE messages");
            }

            // 4. Đo Keyset vs OFFSET trên hội thoại #1 (200.000 tin trong bảng 1.000.000 tin)
            long maxIdConv1;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT MAX(id) FROM messages WHERE conversation_id = 1")) {
                rs.next();
                maxIdConv1 = rs.getLong(1);
            }

            int[] depths = new int[]{0, 10_000, 50_000, 100_000, Math.min(180_000, heavyConvRows - 100)};
            md.append("\n## 3. Phân trang KEYSET (`id < ?`) vs `OFFSET` (hội thoại 200.000 tin trong bảng 1.000.000 tin, limit=30)\n\n");
            md.append("| Độ sâu cuộn (bản ghi) | Keyset p50 (ms) | Keyset p95 (ms) | OFFSET p50 (ms) | OFFSET p95 (ms) | Tỉ lệ nhanh hơn (p95) |\n");
            md.append("|---:|---:|---:|---:|---:|---:|\n");

            for (int depth : depths) {
                long beforeId = Math.max(31L, maxIdConv1 - depth);
                double[] keysetStats = measureKeysetLatency(conn, 1L, depth == 0 ? null : beforeId, 30, 35);
                double[] offsetStats = measureOffsetLatency(conn, 1L, depth, 30, 35);
                double speedup = offsetStats[1] / Math.max(0.01, keysetStats[1]);
                md.append(String.format("| %,d | %.3f | %.3f | %.3f | %.3f | %.1fx |\n",
                        depth, keysetStats[0], keysetStats[1], offsetStats[0], offsetStats[1], speedup));
            }

            // Chụp EXPLAIN thật cho Keyset và OFFSET ở độ sâu 100.000
            md.append("\n### EXPLAIN thực tế từ MariaDB\n\n");
            md.append("**Keyset (`FROM messages FORCE INDEX (idx_messages_conv_id) WHERE conversation_id = 1 AND id < ? ORDER BY id DESC LIMIT 30`):**\n```\n");
            md.append(captureExplain(conn,
                    "EXPLAIN SELECT id, sender_id, client_msg_id, type, body, sent_at FROM messages FORCE INDEX (idx_messages_conv_id) WHERE conversation_id = 1 AND id < "
                            + (maxIdConv1 - 100_000) + " ORDER BY id DESC LIMIT 30"));
            md.append("```\n\n");

            md.append("**OFFSET (`WHERE conversation_id = 1 ORDER BY id DESC LIMIT 30 OFFSET 100000`):**\n```\n");
            md.append(captureExplain(conn,
                    "EXPLAIN SELECT id, sender_id, client_msg_id, type, body, sent_at FROM messages WHERE conversation_id = 1 ORDER BY id DESC LIMIT 30 OFFSET 100000"));
            md.append("```\n\n");

            // Chụp thêm EXPLAIN cho Job Retention xóa theo lô (chứng minh dùng idx_messages_sent_at, không full scan)
            Timestamp cutoff90d = Timestamp.from(Instant.now().minus(90, ChronoUnit.DAYS));
            md.append("**Retention batch SELECT (`WHERE sent_at < ? ORDER BY sent_at ASC LIMIT 5000`):**\n```\n");
            md.append(captureExplain(conn,
                    "EXPLAIN SELECT id FROM messages WHERE sent_at < '" + cutoff90d + "' ORDER BY sent_at ASC LIMIT 5000"));
            md.append("```\n\n");

            // 5. Đo Job Retention xóa theo lô nhỏ 5.000 dòng/lần (50.000 dòng quá hạn)
            long retStartNs = System.nanoTime();
            int retBatches = 0;
            int retDeleted = 0;
            List<Double> perBatchLockMs = new ArrayList<>();
            while (true) {
                long bStart = System.nanoTime();
                int affected;
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM messages WHERE sent_at < ? ORDER BY sent_at ASC LIMIT 5000")) {
                    ps.setTimestamp(1, cutoff90d);
                    affected = ps.executeUpdate();
                }
                double lockMs = (System.nanoTime() - bStart) / 1_000_000.0;
                if (affected == 0) break;
                perBatchLockMs.add(lockMs);
                retDeleted += affected;
                retBatches++;
                if (affected < 5000) break;
                Thread.sleep(20); // nghỉ ngắn giữa các lô
            }
            double retTotalSec = (System.nanoTime() - retStartNs) / 1_000_000_000.0;
            double avgLockMs = perBatchLockMs.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double maxLockMs = perBatchLockMs.stream().mapToDouble(Double::doubleValue).max().orElse(0);

            md.append("## 4. Đo hiệu năng Job Retention (xóa lô 5.000 dòng/lần)\n\n");
            md.append(String.format("- Tổng dòng quá hạn đã xóa: **%,d** (%d lô x 5.000)\n", retDeleted, retBatches));
            md.append(String.format("- Tổng thời gian (kèm nghỉ 20ms/lô): **%.2f giây** (%,.0f dòng/giây)\n", retTotalSec, retDeleted / Math.max(0.01, retTotalSec)));
            md.append(String.format("- Thời gian giữ khóa mỗi lô: trung bình **%.1f ms**, tối đa **%.1f ms** (không khóa bảng lâu)\n", avgLockMs, maxLockMs));

            assertThat(retDeleted).isEqualTo(expiredTarget);
        } finally {
            // Luôn dọn schema benchmark sau khi đo để tiết kiệm dung lượng đĩa
            if (!Boolean.getBoolean("chat.benchmark.keepSchema")) {
                try (Connection rootConn = DriverManager.getConnection(
                        BASE_URL + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Ho_Chi_Minh", USER, PASS);
                     Statement st = rootConn.createStatement()) {
                    st.execute("DROP DATABASE IF EXISTS " + BENCH_SCHEMA);
                }
            }
        }

        Path outPath = Path.of("target", "chat-benchmark-results.md");
        Files.createDirectories(outPath.getParent());
        Files.writeString(outPath, md.toString(), StandardCharsets.UTF_8);
        System.out.println("\n" + md);
    }

    private void createBenchSchemaTables(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE users (
                        id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                        username VARCHAR(50) NOT NULL UNIQUE
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                    """);
            st.execute("""
                    CREATE TABLE conversations (
                        id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                        user_a BIGINT NOT NULL,
                        user_b BIGINT NOT NULL,
                        last_message_id BIGINT NULL,
                        last_message_at DATETIME(3) NULL,
                        last_read_a BIGINT NOT NULL DEFAULT 0,
                        last_read_b BIGINT NOT NULL DEFAULT 0,
                        delivered_a BIGINT NOT NULL DEFAULT 0,
                        delivered_b BIGINT NOT NULL DEFAULT 0,
                        UNIQUE KEY uk_conversations_users (user_a, user_b)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                    """);
            st.execute("""
                    CREATE TABLE messages (
                        id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                        conversation_id BIGINT NOT NULL,
                        sender_id BIGINT NOT NULL,
                        client_msg_id BINARY(16) NOT NULL,
                        type TINYINT NOT NULL DEFAULT 1,
                        body VARCHAR(2000) NOT NULL DEFAULT '',
                        media_ref VARCHAR(255) NULL,
                        sent_at DATETIME(3) NOT NULL,
                        created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
                        UNIQUE KEY uk_messages_conv_client (conversation_id, client_msg_id),
                        KEY idx_messages_conv_id (conversation_id, id),
                        KEY idx_messages_sent_at (sent_at)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                    """);
        }
    }

    private void seedUsersAndConversations(Connection conn, int convCount) throws SQLException {
        conn.setAutoCommit(false);
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO users (username) VALUES (?)")) {
            for (int i = 1; i <= convCount + 2; i++) {
                ps.setString(1, "bench_u" + i);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO conversations (user_a, user_b) VALUES (?, ?)")) {
            for (int i = 1; i <= convCount; i++) {
                ps.setLong(1, 1L);
                ps.setLong(2, i + 1L);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        conn.commit();
        conn.setAutoCommit(true);
    }

    private double benchmarkRowByRow(Connection conn, int count) throws SQLException {
        conn.setAutoCommit(true);
        String sql = "INSERT IGNORE INTO messages (conversation_id, sender_id, client_msg_id, type, body, sent_at, created_at) "
                + "VALUES (1, 1, ?, 1, 'row-by-row bench payload', NOW(3), NOW(3))";
        long start = System.nanoTime();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 1; i <= count; i++) {
                ps.setBytes(1, fastUuidBytes(10_000_000L + i));
                ps.executeUpdate();
            }
        }
        double sec = (System.nanoTime() - start) / 1_000_000_000.0;
        return count / Math.max(0.001, sec);
    }

    private double benchmarkBatchInsert(Connection conn, int count, int batchSize) throws SQLException {
        conn.setAutoCommit(false);
        String sql = "INSERT IGNORE INTO messages (conversation_id, sender_id, client_msg_id, type, body, sent_at, created_at) "
                + "VALUES (1, 1, ?, 1, 'batch bench payload', NOW(3), NOW(3))";
        long seedOffset = 20_000_000L + batchSize * 100_000L;
        long start = System.nanoTime();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int done = 0;
            while (done < count) {
                int chunk = Math.min(batchSize, count - done);
                for (int k = 0; k < chunk; k++) {
                    ps.setBytes(1, fastUuidBytes(seedOffset + done + k));
                    ps.addBatch();
                }
                ps.executeBatch();
                conn.commit();
                done += chunk;
            }
        } finally {
            conn.setAutoCommit(true);
        }
        double sec = (System.nanoTime() - start) / 1_000_000_000.0;
        return count / Math.max(0.001, sec);
    }

    private double[] measureTableSizesMb(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("ANALYZE TABLE messages");
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT data_length, index_length FROM information_schema.TABLES WHERE table_schema = ? AND table_name = 'messages'")) {
            ps.setString(1, BENCH_SCHEMA);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new double[]{
                            rs.getLong(1) / (1024.0 * 1024.0),
                            rs.getLong(2) / (1024.0 * 1024.0)
                    };
                }
            }
        }
        return new double[]{0, 0};
    }

    private double[] measureKeysetLatency(Connection conn, long convId, Long beforeId, int limit, int runs) throws SQLException {
        String sql = beforeId == null
                ? "SELECT id, sender_id, client_msg_id, type, body, sent_at FROM messages FORCE INDEX (idx_messages_conv_id) WHERE conversation_id = ? ORDER BY id DESC LIMIT ?"
                : "SELECT id, sender_id, client_msg_id, type, body, sent_at FROM messages FORCE INDEX (idx_messages_conv_id) WHERE conversation_id = ? AND id < ? ORDER BY id DESC LIMIT ?";
        List<Double> samples = new ArrayList<>(runs);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int r = 0; r < runs + 5; r++) {
                long t0 = System.nanoTime();
                ps.setLong(1, convId);
                if (beforeId == null) {
                    ps.setInt(2, limit);
                } else {
                    ps.setLong(2, beforeId);
                    ps.setInt(3, limit);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) { rs.getLong(1); }
                }
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                if (r >= 5) samples.add(ms); // bỏ qua 5 lượt warm-up
            }
        }
        return percentiles(samples);
    }

    private double[] measureOffsetLatency(Connection conn, long convId, int offset, int limit, int runs) throws SQLException {
        String sql = "SELECT id, sender_id, client_msg_id, type, body, sent_at FROM messages WHERE conversation_id = ? ORDER BY id DESC LIMIT ? OFFSET ?";
        List<Double> samples = new ArrayList<>(runs);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int r = 0; r < runs + 3; r++) {
                long t0 = System.nanoTime();
                ps.setLong(1, convId);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) { rs.getLong(1); }
                }
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                if (r >= 3) samples.add(ms);
            }
        }
        return percentiles(samples);
    }

    private String captureExplain(Connection conn, String explainSql) throws SQLException {
        StringBuilder sb = new StringBuilder();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(explainSql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int cols = meta.getColumnCount();
            for (int c = 1; c <= cols; c++) {
                if (c > 1) sb.append(" | ");
                sb.append(meta.getColumnLabel(c));
            }
            sb.append('\n');
            while (rs.next()) {
                for (int c = 1; c <= cols; c++) {
                    if (c > 1) sb.append(" | ");
                    sb.append(rs.getString(c));
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static double[] percentiles(List<Double> values) {
        Collections.sort(values);
        double p50 = values.get((int) Math.floor(values.size() * 0.50));
        double p95 = values.get(Math.min(values.size() - 1, (int) Math.floor(values.size() * 0.95)));
        return new double[]{p50, p95};
    }

    private static byte[] fastUuidBytes(long seq) {
        ByteBuffer bb = ByteBuffer.allocate(16);
        bb.putLong(0x4D41544348494E47L);
        bb.putLong(seq);
        return bb.array();
    }
}
