package com.matching.server.chat;

import com.matching.server.chat.ChatAuthorizationService.ConversationRow;
import com.matching.server.chat.ChatDtos.*;
import com.matching.server.chat.ChatExceptions.ChatBackpressureException;
import com.matching.server.chat.ChatExceptions.ChatForbiddenException;
import com.matching.server.event.SimulationInteractionEvents.ChatMessagesPersistedEvent;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;

/**
 * Dịch vụ ghi tin nhắn THEO LÔ bằng JdbcTemplate.batchUpdate (INSERT IGNORE) + Bounded BlockingQueue.
 *
 * Bảo đảm kiến trúc:
 * 1. KHÔNG dùng Hibernate batch với khóa IDENTITY; dùng thuần JdbcTemplate.batchUpdate kết hợp
 *    rewriteBatchedStatements=true trên MySQL Connector/J.
 * 2. Hàng đợi ghi hữu hạn (ArrayBlockingQueue) giảm áp lực đồng thời & gom lô; khi đầy từ chối ngay
 *    bằng ChatBackpressureException (HTTP 503 + Retry-After) để Agent gửi lại, KHÔNG mất âm thầm.
 * 3. HTTP chỉ trả acceptedClientMsgIds SAU KHI transaction DB commit xong -> 0 mất tin, 0 trùng tin.
 * 4. Cập nhật bảng conversations (last_message_id, last_message_at, unread_count_*, watermark)
 *    ĐÚNG 1 LẦN cho mỗi hội thoại trong lô, không cập nhật theo từng tin.
 * 5. TUYỆT ĐỐI KHÔNG ghi nội dung tin nhắn (body) vào log.
 */
@Service
public class ChatBatchWriteService {

    private static final Logger log = LoggerFactory.getLogger(ChatBatchWriteService.class);

    private static final String INSERT_IGNORE_MSG_SQL =
            "INSERT IGNORE INTO messages "
                    + "(conversation_id, sender_id, client_msg_id, type, body, media_ref, media_size, media_mime, media_sha256, sent_at, expires_at, expired_notified, created_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, b'0', NOW(3))";

    private record PendingWriteJob(
            long senderId,
            List<SyncMessageItem> items,
            CompletableFuture<ChatSyncUploadResponse> future
    ) {}

    private record ValidatedItem(
            String clientMsgIdStr,
            byte[] clientMsgIdBytes,
            long conversationId,
            long senderId,
            long partnerId,
            int type,
            String sanitizedBody,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAtEpochMs
    ) {}

    private record BatchWriteTxResult(
            ChatSyncUploadResponse response,
            Map<Long, List<ChatMessageDto>> newMessagesByRecipient
    ) {}

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ChatProperties chatProperties;
    private final ChatAuthorizationService authorizationService;
    private final ChatMediaService mediaService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ApplicationEventPublisher eventPublisher;

    private BlockingQueue<PendingWriteJob> writeQueue;
    private ExecutorService workerPool;
    private volatile boolean running = true;
    private volatile boolean workersPausedForTest = false;

    public ChatBatchWriteService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ChatProperties chatProperties,
            ChatAuthorizationService authorizationService,
            ChatMediaService mediaService,
            SimpMessagingTemplate messagingTemplate
    ) {
        this(jdbcTemplate, transactionManager, chatProperties, authorizationService, mediaService, messagingTemplate, null);
    }

    @Autowired
    public ChatBatchWriteService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ChatProperties chatProperties,
            ChatAuthorizationService authorizationService,
            ChatMediaService mediaService,
            SimpMessagingTemplate messagingTemplate,
            ApplicationEventPublisher eventPublisher
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.chatProperties = chatProperties;
        this.authorizationService = authorizationService;
        this.mediaService = mediaService;
        this.messagingTemplate = messagingTemplate;
        this.eventPublisher = eventPublisher;
    }

    @PostConstruct
    public void startWorkers() {
        int capacity = Math.max(1, chatProperties.getSync().getWriteQueueCapacity());
        int threads = Math.max(1, chatProperties.getSync().getWriteWorkerThreads());
        this.writeQueue = new ArrayBlockingQueue<>(capacity);
        this.running = true;
        this.workerPool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "chat-batch-writer");
            t.setDaemon(true);
            return t;
        });
        for (int i = 0; i < threads; i++) {
            workerPool.submit(this::workerLoop);
        }
        log.info("[ChatBatchWrite] Đã khởi động {} worker ghi lô (queueCapacity={}, maxBatchSize={})",
                threads, capacity, chatProperties.getSync().getMaxBatchSize());
    }

    @PreDestroy
    public void stopWorkers() {
        running = false;
        if (workerPool != null) {
            workerPool.shutdownNow();
        }
    }

    /**
     * Tiếp nhận lô tin từ POST /api/chat/sync -> đẩy vào BlockingQueue hữu hạn và chờ commit DB.
     */
    public ChatSyncUploadResponse submitSyncBatch(Long senderId, ChatSyncUploadRequest request) {
        if (request == null || request.messages() == null || request.messages().isEmpty()) {
            throw new IllegalArgumentException("Lô đồng bộ không được rỗng");
        }
        int maxBatch = Math.max(1, chatProperties.getSync().getMaxBatchSize());
        if (request.messages().size() > maxBatch) {
            throw new IllegalArgumentException(
                    "Vượt kích thước lô tối đa (" + maxBatch + " tin/yêu cầu)");
        }

        PendingWriteJob job = new PendingWriteJob(senderId, request.messages(), new CompletableFuture<>());
        boolean accepted;
        try {
            accepted = writeQueue.offer(
                    job,
                    Math.max(1L, chatProperties.getSync().getWriteQueueOfferTimeoutMs()),
                    TimeUnit.MILLISECONDS
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatBackpressureException(
                    "Hệ thống ghi tin đang bận, vui lòng thử lại",
                    chatProperties.getSync().getRetryAfterSeconds()
            );
        }

        if (!accepted) {
            log.warn("[ChatBatchWrite] Hàng đợi ghi đầy (capacity={}), từ chối có kiểm soát 503 cho userId={}",
                    chatProperties.getSync().getWriteQueueCapacity(), senderId);
            throw new ChatBackpressureException(
                    "Hàng đợi ghi lịch sử chat đang đầy, vui lòng gửi lại sau",
                    chatProperties.getSync().getRetryAfterSeconds()
            );
        }

        try {
            return job.future().get(30, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("Lỗi ghi lô tin nhắn vào CSDL", cause);
        } catch (TimeoutException e) {
            throw new ChatBackpressureException(
                    "Quá thời gian chờ ghi lô, vui lòng gửi lại",
                    chatProperties.getSync().getRetryAfterSeconds()
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatBackpressureException(
                    "Yêu cầu ghi lô bị gián đoạn, vui lòng gửi lại",
                    chatProperties.getSync().getRetryAfterSeconds()
            );
        }
    }

    private void workerLoop() {
        while (running) {
            try {
                if (workersPausedForTest) {
                    Thread.sleep(25);
                    continue;
                }
                PendingWriteJob first = writeQueue.poll(200, TimeUnit.MILLISECONDS);
                if (first == null) continue;

                List<PendingWriteJob> coalesced = new ArrayList<>();
                coalesced.add(first);
                int totalMsgs = first.items().size();

                long deadline = System.currentTimeMillis() + Math.max(0L, chatProperties.getSync().getWriteCoalesceMaxWaitMs());
                int maxCoalesce = Math.max(first.items().size(), chatProperties.getSync().getWriteCoalesceMaxMessages());

                while (totalMsgs < maxCoalesce && !workersPausedForTest) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) break;
                    PendingWriteJob next = writeQueue.poll(Math.min(remain, 5L), TimeUnit.MILLISECONDS);
                    if (next == null) break;
                    coalesced.add(next);
                    totalMsgs += next.items().size();
                }

                for (PendingWriteJob job : coalesced) {
                    try {
                        ChatSyncUploadResponse res = executeBatchWriteTransactional(job.senderId(), job.items());
                        job.future().complete(res);
                    } catch (Throwable ex) {
                        job.future().completeExceptionally(ex);
                    }
                }
            } catch (InterruptedException e) {
                if (!running) break;
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                log.error("[ChatBatchWrite] Lỗi không mong muốn trong worker ghi lô: {}", t.getMessage());
            }
        }
    }

    /**
     * Thực thi ghi lô idempotent trong 1 transaction JDBC thuần (không dùng Hibernate batch).
     * Sau khi commit thành công, đẩy sự kiện STOMP CHAT_MESSAGES_RELAY tới đối phương để hỗ trợ Hybrid Internet Relay
     * (khi đối phương ở ngoài LAN không có Peer Agent; nếu ở LAN đã nhận P2P trước đó, frontend tự khử trùng bằng clientMsgId).
     */
    public ChatSyncUploadResponse executeBatchWriteTransactional(long senderId, List<SyncMessageItem> rawItems) {
        BatchWriteTxResult txResult = transactionTemplate.execute(status -> writeBatchInternal(senderId, rawItems));
        if (txResult == null) {
            return new ChatSyncUploadResponse(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, 0);
        }
        publishStompRelayAfterCommit(senderId, txResult.newMessagesByRecipient());
        return txResult.response();
    }

    private void publishStompRelayAfterCommit(long senderId, Map<Long, List<ChatMessageDto>> newMessagesByRecipient) {
        if (newMessagesByRecipient == null || newMessagesByRecipient.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, List<ChatMessageDto>> entry : newMessagesByRecipient.entrySet()) {
            long recipientId = entry.getKey();
            List<ChatMessageDto> msgs = entry.getValue();
            if (msgs == null || msgs.isEmpty()) continue;
            try {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("eventType", "CHAT_MESSAGES_RELAY");
                payload.put("senderId", senderId);
                payload.put("conversationId", msgs.get(0).conversationId());
                payload.put("messages", msgs);
                messagingTemplate.convertAndSend("/topic/chat-events/" + recipientId, payload);
                if (eventPublisher != null) {
                    eventPublisher.publishEvent(new ChatMessagesPersistedEvent(
                            senderId,
                            recipientId,
                            msgs.get(0).conversationId(),
                            List.copyOf(msgs)
                    ));
                }
            } catch (Exception ex) {
                log.warn("[ChatRelay] Không thể đẩy STOMP relay tới userId={}: {}", recipientId, ex.getMessage());
            }
        }
    }

    private BatchWriteTxResult writeBatchInternal(long senderId, List<SyncMessageItem> rawItems) {
        int maxBodyLength = Math.max(1, chatProperties.getSync().getMaxBodyLength());
        int ttlDays = Math.max(1, chatProperties.getSync().getOfflineTtlDays());
        Timestamp expiresAtTs = Timestamp.from(Instant.now().plus(ttlDays, ChronoUnit.DAYS));

        List<RejectedMessageRef> rejected = new ArrayList<>();
        Map<Long, ConversationRow> convCacheByPartner = new HashMap<>();
        Map<Long, String> authErrorByPartner = new HashMap<>();

        // Khử trùng ngay trong chính lô đầu vào theo (convId + clientMsgId)
        Map<Long, LinkedHashMap<String, ValidatedItem>> byConversation = new LinkedHashMap<>();
        int intraBatchDuplicates = 0;

        for (SyncMessageItem item : rawItems) {
            if (item == null || item.clientMsgId() == null || item.clientMsgId().isBlank()) {
                rejected.add(new RejectedMessageRef("", "INVALID_ID", "Thiếu clientMsgId"));
                continue;
            }
            String clientIdStr = item.clientMsgId().trim().toLowerCase(Locale.ROOT);
            byte[] clientIdBytes;
            try {
                clientIdBytes = UuidBinaryUtil.toBytes(clientIdStr);
            } catch (IllegalArgumentException ex) {
                rejected.add(new RejectedMessageRef(clientIdStr, "INVALID_UUID", ex.getMessage()));
                continue;
            }

            if (item.targetUserId() == null || item.targetUserId() <= 0 || item.targetUserId().equals(senderId)) {
                rejected.add(new RejectedMessageRef(clientIdStr, "INVALID_TARGET", "targetUserId không hợp lệ"));
                continue;
            }

            long partnerId = item.targetUserId();
            if (authErrorByPartner.containsKey(partnerId)) {
                rejected.add(new RejectedMessageRef(clientIdStr, "FORBIDDEN", authErrorByPartner.get(partnerId)));
                continue;
            }

            ConversationRow conv = convCacheByPartner.get(partnerId);
            if (conv == null) {
                try {
                    conv = authorizationService.ensureAuthorizedConversation(senderId, partnerId);
                    if (item.conversationId() != null && item.conversationId() > 0 && item.conversationId() != conv.id()) {
                        rejected.add(new RejectedMessageRef(clientIdStr, "CONVERSATION_MISMATCH",
                                "conversationId không khớp với cặp người dùng"));
                        continue;
                    }
                    convCacheByPartner.put(partnerId, conv);
                } catch (ChatForbiddenException ex) {
                    authErrorByPartner.put(partnerId, ex.getMessage());
                    rejected.add(new RejectedMessageRef(clientIdStr, "FORBIDDEN", ex.getMessage()));
                    continue;
                }
            }

            int msgType = item.type() != null ? item.type() : ChatDtos.MSG_TYPE_TEXT;
            if (msgType < 1 || msgType > 5) {
                rejected.add(new RejectedMessageRef(clientIdStr, "INVALID_TYPE", "Loại tin nhắn không hợp lệ"));
                continue;
            }

            String sanitizedBody = sanitizeBody(item.body());
            if (sanitizedBody.length() > maxBodyLength) {
                rejected.add(new RejectedMessageRef(clientIdStr, "BODY_TOO_LONG",
                        "Nội dung tin vượt quá giới hạn " + maxBodyLength + " ký tự"));
                continue;
            }

            String mediaRef = item.mediaRef() != null && !item.mediaRef().isBlank() ? item.mediaRef().trim() : null;
            if (mediaRef != null) {
                if (mediaRef.length() > 255 || !mediaRef.matches("^[a-zA-Z0-9_\\-]{8,255}$")) {
                    rejected.add(new RejectedMessageRef(clientIdStr, "INVALID_MEDIA_REF", "mediaRef không hợp lệ"));
                    continue;
                }
                if (!mediaService.verifyMediaBelongsToConversation(mediaRef, conv.id())) {
                    rejected.add(new RejectedMessageRef(clientIdStr, "MEDIA_NOT_FOUND",
                            "mediaRef không tồn tại trong hội thoại này"));
                    continue;
                }
            }

            if (sanitizedBody.isEmpty() && mediaRef == null && msgType == ChatDtos.MSG_TYPE_TEXT) {
                rejected.add(new RejectedMessageRef(clientIdStr, "EMPTY_BODY", "Tin nhắn văn bản không được rỗng"));
                continue;
            }

            long sentAtMs = item.sentAtEpochMs() != null && item.sentAtEpochMs() > 0
                    ? item.sentAtEpochMs()
                    : System.currentTimeMillis();

            LinkedHashMap<String, ValidatedItem> convMap = byConversation.computeIfAbsent(conv.id(), k -> new LinkedHashMap<>());
            if (convMap.containsKey(clientIdStr)) {
                intraBatchDuplicates++;
                continue;
            }

            convMap.put(clientIdStr, new ValidatedItem(
                    clientIdStr,
                    clientIdBytes,
                    conv.id(),
                    senderId,
                    partnerId,
                    msgType,
                    sanitizedBody,
                    mediaRef,
                    item.mediaSize(),
                    sanitizeShort(item.mediaMime(), 100),
                    sanitizeShort(item.mediaSha256(), 64),
                    sentAtMs
            ));
        }

        List<AcceptedMessageRef> acceptedItems = new ArrayList<>();
        List<String> acceptedClientIds = new ArrayList<>();
        Map<Long, List<ChatMessageDto>> newMessagesByRecipient = new LinkedHashMap<>();
        int newlyInsertedTotal = 0;
        int duplicateIgnoredTotal = intraBatchDuplicates;
        Instant nowInstant = Instant.now();

        // Xử lý từng hội thoại: 1 SELECT kiểm tra trùng -> 1 batchUpdate INSERT IGNORE -> 1 SELECT lấy serverId -> 1 UPDATE conversations
        for (Map.Entry<Long, LinkedHashMap<String, ValidatedItem>> entry : byConversation.entrySet()) {
            long convId = entry.getKey();
            Collection<ValidatedItem> convItems = entry.getValue().values();
            if (convItems.isEmpty()) continue;

            // 1. Tra cứu các client_msg_id đã tồn tại trước đó để tính chính xác unread_count
            Map<String, Long> existingIds = findExistingServerIds(convId, convItems);

            List<ValidatedItem> toInsert = new ArrayList<>();
            for (ValidatedItem vi : convItems) {
                if (existingIds.containsKey(vi.clientMsgIdStr())) {
                    duplicateIgnoredTotal++;
                } else {
                    toInsert.add(vi);
                }
            }

            // 2. Chèn theo lô bằng JdbcTemplate.batchUpdate với INSERT IGNORE (idempotent khi đồng thời)
            if (!toInsert.isEmpty()) {
                List<Object[]> batchArgs = new ArrayList<>(toInsert.size());
                for (ValidatedItem vi : toInsert) {
                    batchArgs.add(new Object[]{
                            vi.conversationId(),
                            vi.senderId(),
                            vi.clientMsgIdBytes(),
                            vi.type(),
                            vi.sanitizedBody(),
                            vi.mediaRef(),
                            vi.mediaSize(),
                            vi.mediaMime(),
                            vi.mediaSha256(),
                            new Timestamp(vi.sentAtEpochMs()),
                            expiresAtTs
                    });
                }
                jdbcTemplate.batchUpdate(INSERT_IGNORE_MSG_SQL, batchArgs);
            }

            // 3. Tra cứu lại toàn bộ serverId của các bản tin trong hội thoại (kể cả trùng lặp đồng thời)
            Map<String, Long> finalIds = toInsert.isEmpty()
                    ? existingIds
                    : findExistingServerIds(convId, convItems);

            long maxNewServerId = 0L;
            long maxNewSentAtMs = 0L;
            int actuallyNewCount = 0;

            for (ValidatedItem vi : convItems) {
                Long serverId = finalIds.get(vi.clientMsgIdStr());
                if (serverId != null) {
                    acceptedClientIds.add(vi.clientMsgIdStr());
                    acceptedItems.add(new AcceptedMessageRef(vi.clientMsgIdStr(), serverId, convId));
                    if (!existingIds.containsKey(vi.clientMsgIdStr())) {
                        actuallyNewCount++;
                        if (serverId > maxNewServerId) {
                            maxNewServerId = serverId;
                        }
                        if (vi.sentAtEpochMs() > maxNewSentAtMs) {
                            maxNewSentAtMs = vi.sentAtEpochMs();
                        }
                        newMessagesByRecipient
                                .computeIfAbsent(vi.partnerId(), k -> new ArrayList<>())
                                .add(new ChatMessageDto(
                                        serverId,
                                        convId,
                                        senderId,
                                        senderId,
                                        vi.clientMsgIdStr(),
                                        vi.type(),
                                        vi.sanitizedBody(),
                                        vi.mediaRef(),
                                        vi.mediaSize(),
                                        vi.mediaMime(),
                                        vi.mediaSha256(),
                                        vi.sentAtEpochMs(),
                                        nowInstant
                                ));
                    }
                }
            }

            newlyInsertedTotal += actuallyNewCount;

            // 4. Cập nhật conversations ĐÚNG 1 LẦN cho toàn bộ lô tin mới của hội thoại này
            if (actuallyNewCount > 0 && maxNewServerId > 0) {
                Timestamp maxSentTs = new Timestamp(maxNewSentAtMs);
                jdbcTemplate.update(
                        "UPDATE conversations SET "
                                + "last_message_id = CASE WHEN last_message_id IS NULL OR last_message_id < ? THEN ? ELSE last_message_id END, "
                                + "last_message_at = CASE WHEN last_message_at IS NULL OR last_message_at < ? THEN ? ELSE last_message_at END, "
                                + "delivered_a = CASE WHEN user_a = ? THEN GREATEST(delivered_a, ?) ELSE delivered_a END, "
                                + "last_read_a = CASE WHEN user_a = ? THEN GREATEST(last_read_a, ?) ELSE last_read_a END, "
                                + "unread_count_a = CASE WHEN user_a <> ? THEN unread_count_a + ? ELSE unread_count_a END, "
                                + "delivered_b = CASE WHEN user_b = ? THEN GREATEST(delivered_b, ?) ELSE delivered_b END, "
                                + "last_read_b = CASE WHEN user_b = ? THEN GREATEST(last_read_b, ?) ELSE last_read_b END, "
                                + "unread_count_b = CASE WHEN user_b <> ? THEN unread_count_b + ? ELSE unread_count_b END, "
                                + "updated_at = NOW(3) "
                                + "WHERE id = ?",
                        maxNewServerId, maxNewServerId,
                        maxSentTs, maxSentTs,
                        senderId, maxNewServerId,
                        senderId, maxNewServerId,
                        senderId, actuallyNewCount,
                        senderId, maxNewServerId,
                        senderId, maxNewServerId,
                        senderId, actuallyNewCount,
                        convId
                );
            }
        }

        // Log chỉ metadata số lượng, TUYỆT ĐỐI KHÔNG log nội dung tin nhắn
        log.debug("[ChatBatchWrite] userId={} accepted={} new={} dup={} rejected={}",
                senderId, acceptedClientIds.size(), newlyInsertedTotal, duplicateIgnoredTotal, rejected.size());

        ChatSyncUploadResponse response = new ChatSyncUploadResponse(
                acceptedClientIds,
                acceptedItems,
                rejected,
                newlyInsertedTotal,
                duplicateIgnoredTotal
        );
        return new BatchWriteTxResult(response, newMessagesByRecipient);
    }

    private Map<String, Long> findExistingServerIds(long conversationId, Collection<ValidatedItem> items) {
        if (items.isEmpty()) return Collections.emptyMap();
        String placeholders = String.join(",", Collections.nCopies(items.size(), "?"));
        Object[] params = new Object[items.size() + 1];
        params[0] = conversationId;
        int idx = 1;
        for (ValidatedItem vi : items) {
            params[idx++] = vi.clientMsgIdBytes();
        }

        Map<String, Long> result = new HashMap<>(items.size() * 2);
        jdbcTemplate.query(
                "SELECT id, client_msg_id FROM messages WHERE conversation_id = ? AND client_msg_id IN (" + placeholders + ")",
                rs -> {
                    long id = rs.getLong("id");
                    byte[] raw = rs.getBytes("client_msg_id");
                    result.put(UuidBinaryUtil.fromBytes(raw), id);
                },
                params
        );
        return result;
    }

    public static String sanitizeBody(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            // Loại bỏ ký tự điều khiển nguy hiểm (bao gồm NUL 0x00), giữ lại xuống dòng và tab
            if (c == '\n' || c == '\r' || c == '\t' || c >= 0x20) {
                if (c != 0x7F) {
                    sb.append(c);
                }
            }
        }
        return sb.toString().trim();
    }

    private static String sanitizeShort(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) return null;
        String clean = sanitizeBody(raw);
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    // Các phương thức hỗ trợ kiểm thử chịu lỗi & áp lực hàng đợi
    public int getPendingQueueSize() {
        return writeQueue != null ? writeQueue.size() : 0;
    }

    public void setWorkersPausedForTest(boolean paused) {
        this.workersPausedForTest = paused;
    }

    public void reconfigureQueueCapacityForTest(int newCapacity) {
        this.writeQueue = new ArrayBlockingQueue<>(Math.max(1, newCapacity));
    }
}
