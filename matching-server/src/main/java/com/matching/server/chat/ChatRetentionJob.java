package com.matching.server.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.chat.ChatDtos.ExpiredMessageNoticeDto;
import com.matching.server.chat.ChatDtos.RetentionRunResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.zip.GZIPOutputStream;

/**
 * Job quản lý vòng đời dữ liệu trên Server:
 * 1. Dọn tin nhắn quá hạn app.chat.retention.days (mặc định 90 ngày) theo từng lô nhỏ
 *    (mặc định 5.000 dòng/lần, nghỉ giữa các lô để tránh khóa bảng InnoDB lâu).
 * 2. Tùy chọn xuất bản sao lưu NDJSON.gz trước khi xóa (app.chat.retention.archive-before-delete).
 * 3. Dọn kèm tệp media liên quan tới các tin nhắn bị xóa.
 * 4. Quét tin offline quá hạn TTL (mặc định 30 ngày) mà bên nhận chưa nhận -> thông báo cho người gửi qua STOMP.
 *
 * Bảo mật: TUYỆT ĐỐI KHÔNG ghi nội dung tin nhắn ra log.
 */
@Service
public class ChatRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(ChatRetentionJob.class);
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneId.systemDefault());

    private record ExpiredRow(
            long id,
            long conversationId,
            long senderId,
            String clientMsgId,
            int type,
            String body,
            String mediaRef,
            long sentAtEpochMs
    ) {}

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ChatProperties chatProperties;
    private final ChatMediaService mediaService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    public ChatRetentionJob(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ChatProperties chatProperties,
            ChatMediaService mediaService,
            SimpMessagingTemplate messagingTemplate,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.chatProperties = chatProperties;
        this.mediaService = mediaService;
        this.messagingTemplate = messagingTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(cron = "${app.chat.retention.cron:0 15 3 * * *}")
    public void scheduledRetentionCleanup() {
        if (!chatProperties.getSync().isEnabled()) {
            return;
        }
        runRetentionCleanup(Instant.now().minus(Math.max(1, chatProperties.getRetention().getDays()), ChronoUnit.DAYS));
    }

    public RetentionRunResult runRetentionCleanup(Instant cutoffExclusive) {
        long startNs = System.nanoTime();
        int batchSize = Math.max(100, chatProperties.getRetention().getBatchDeleteSize());
        long pauseMs = Math.max(0L, chatProperties.getRetention().getBatchPauseMs());
        boolean archive = chatProperties.getRetention().isArchiveBeforeDelete();

        Timestamp cutoffTs = Timestamp.from(cutoffExclusive);
        long totalDeletedMessages = 0L;
        long totalDeletedMedia = 0L;
        int batchesExecuted = 0;
        Path archivePath = null;
        BufferedWriter archiveWriter = null;

        try {
            while (true) {
                List<ExpiredRow> batch = jdbcTemplate.query(
                        "SELECT id, conversation_id, sender_id, client_msg_id, type, body, media_ref, sent_at "
                                + "FROM messages WHERE sent_at < ? ORDER BY sent_at ASC LIMIT ?",
                        (rs, i) -> new ExpiredRow(
                                rs.getLong("id"),
                                rs.getLong("conversation_id"),
                                rs.getLong("sender_id"),
                                UuidBinaryUtil.fromBytes(rs.getBytes("client_msg_id")),
                                rs.getInt("type"),
                                rs.getString("body"),
                                rs.getString("media_ref"),
                                rs.getTimestamp("sent_at").getTime()
                        ),
                        cutoffTs, batchSize
                );

                if (batch.isEmpty()) {
                    break;
                }

                if (archive) {
                    if (archiveWriter == null) {
                        Path dir = Paths.get(chatProperties.getRetention().getArchiveDir()).toAbsolutePath().normalize();
                        Files.createDirectories(dir);
                        archivePath = dir.resolve("chat-retention-" + FILE_TS.format(Instant.now()) + ".ndjson.gz");
                        archiveWriter = new BufferedWriter(new OutputStreamWriter(
                                new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(archivePath))),
                                StandardCharsets.UTF_8
                        ));
                    }
                    for (ExpiredRow row : batch) {
                        Map<String, Object> record = new LinkedHashMap<>();
                        record.put("id", row.id());
                        record.put("conversationId", row.conversationId());
                        record.put("senderId", row.senderId());
                        record.put("clientMsgId", row.clientMsgId());
                        record.put("type", row.type());
                        record.put("body", row.body());
                        record.put("mediaRef", row.mediaRef());
                        record.put("sentAtEpochMs", row.sentAtEpochMs());
                        archiveWriter.write(objectMapper.writeValueAsString(record));
                        archiveWriter.newLine();
                    }
                    archiveWriter.flush();
                }

                List<Long> ids = new ArrayList<>(batch.size());
                List<String> mediaRefs = new ArrayList<>();
                for (ExpiredRow row : batch) {
                    ids.add(row.id());
                    if (row.mediaRef() != null && !row.mediaRef().isBlank()) {
                        mediaRefs.add(row.mediaRef());
                    }
                }

                long deletedInBatch = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
                    int affected = jdbcTemplate.update(
                            "DELETE FROM messages WHERE id IN (" + placeholders + ")",
                            ids.toArray()
                    );
                    return affected > 0;
                })) ? ids.size() : 0L;

                long mediaCleaned = mediaService.deleteMediaByRefs(mediaRefs);

                totalDeletedMessages += deletedInBatch;
                totalDeletedMedia += mediaCleaned;
                batchesExecuted++;

                if (batch.size() < batchSize) {
                    break;
                }

                if (pauseMs > 0) {
                    Thread.sleep(pauseMs);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[ChatRetention] Job dọn tin bị gián đoạn giữa chừng");
        } catch (Exception e) {
            log.error("[ChatRetention] Lỗi khi thực thi job dọn tin nhắn hết hạn: {}", e.getMessage());
            throw new IllegalStateException("Lỗi chạy job dọn lịch sử chat", e);
        } finally {
            if (archiveWriter != null) {
                try {
                    archiveWriter.close();
                } catch (Exception ignored) {}
            }
        }

        long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
        if (totalDeletedMessages > 0 || batchesExecuted > 0) {
            log.info("[ChatRetention] Hoàn tất dọn lô: deletedMessages={}, deletedMedia={}, batches={}, durationMs={}",
                    totalDeletedMessages, totalDeletedMedia, batchesExecuted, durationMs);
        }

        return new RetentionRunResult(
                totalDeletedMessages,
                totalDeletedMedia,
                batchesExecuted,
                archivePath != null ? archivePath.toString() : null,
                durationMs
        );
    }

    /**
     * Thông báo cho người gửi khi tin nhắn offline đã vượt quá TTL (mặc định 30 ngày) mà bên nhận chưa từng nhận.
     */
    @Scheduled(cron = "${app.chat.retention.offline-expiry-cron:0 */10 * * * *}")
    public void scheduledOfflineExpiryNotifications() {
        if (!chatProperties.getSync().isEnabled()) {
            return;
        }
        processExpiredOfflineNotifications();
    }

    private record ExpiredNoticeRow(
            long id,
            long conversationId,
            long senderId,
            long recipientId,
            String clientMsgId,
            long sentAtEpochMs,
            long expiresAtEpochMs
    ) {}

    public List<ExpiredMessageNoticeDto> processExpiredOfflineNotifications() {
        List<ExpiredNoticeRow> rows = jdbcTemplate.query(
                "SELECT m.id, m.conversation_id, m.sender_id, m.client_msg_id, m.sent_at, m.expires_at, "
                        + "CASE WHEN c.user_a = m.sender_id THEN c.user_b ELSE c.user_a END AS recipient_id "
                        + "FROM messages m "
                        + "JOIN conversations c ON c.id = m.conversation_id "
                        + "WHERE m.expires_at IS NOT NULL "
                        + "  AND m.expires_at <= NOW(3) "
                        + "  AND m.expired_notified = b'0' "
                        + "  AND (CASE WHEN c.user_a = m.sender_id THEN c.delivered_b ELSE c.delivered_a END) < m.id "
                        + "ORDER BY m.id ASC LIMIT 500",
                (rs, i) -> new ExpiredNoticeRow(
                        rs.getLong("id"),
                        rs.getLong("conversation_id"),
                        rs.getLong("sender_id"),
                        rs.getLong("recipient_id"),
                        UuidBinaryUtil.fromBytes(rs.getBytes("client_msg_id")),
                        rs.getTimestamp("sent_at").getTime(),
                        rs.getTimestamp("expires_at").getTime()
                )
        );

        if (rows.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> ids = new ArrayList<>(rows.size());
        List<ExpiredMessageNoticeDto> notices = new ArrayList<>(rows.size());
        Map<Long, List<ExpiredMessageNoticeDto>> bySender = new LinkedHashMap<>();

        for (ExpiredNoticeRow r : rows) {
            ids.add(r.id());
            ExpiredMessageNoticeDto dto = new ExpiredMessageNoticeDto(
                    r.id(), r.conversationId(), r.recipientId(), r.clientMsgId(), r.sentAtEpochMs(), r.expiresAtEpochMs()
            );
            notices.add(dto);
            bySender.computeIfAbsent(r.senderId(), k -> new ArrayList<>()).add(dto);
        }

        transactionTemplate.executeWithoutResult(status -> {
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            jdbcTemplate.update(
                    "UPDATE messages SET expired_notified = b'1' WHERE id IN (" + placeholders + ")",
                    ids.toArray()
            );
        });

        // Gửi thông báo hết hạn qua STOMP tới từng người gửi (không chứa nội dung tin nhắn)
        for (Map.Entry<Long, List<ExpiredMessageNoticeDto>> e : bySender.entrySet()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("eventType", "OFFLINE_MESSAGES_EXPIRED");
            payload.put("notices", e.getValue());
            messagingTemplate.convertAndSend("/topic/chat-events/" + e.getKey(), payload);
        }

        log.info("[ChatExpiry] Đã đánh dấu và thông báo {} tin nhắn offline quá hạn TTL", notices.size());
        return notices;
    }
}
