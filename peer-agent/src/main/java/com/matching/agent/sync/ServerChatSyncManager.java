package com.matching.agent.sync;

import com.matching.agent.config.AgentConfig;
import com.matching.agent.storage.SqliteLocalChatStore;
import com.matching.agent.storage.SqliteLocalChatStore.LocalMessageRecord;
import com.matching.agent.util.JsonCodec;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Bộ đồng bộ theo lô giữa Peer Agent (SQLite) và Server trung tâm (/api/chat/sync):
 * 1. Gom tin gửi đi chưa đồng bộ (chỉ tin do người dùng hiện tại GỬI) và gửi POST /api/chat/sync
 *    mỗi N giây (mặc định 3s) hoặc ngay khi đủ M tin (mặc định 20 tin).
 * 2. Nhận danh sách acceptedItems -> cập nhật sync_state='SYNCED', server_id, conversation_id vào SQLite.
 * 3. Nếu server trả 429/503/5xx hoặc rớt mạng -> giữ nguyên UNSYNCED và backoff lũy tiến (0 mất tin).
 * 4. Kéo tin offline bằng GET /api/chat/sync?since=<cursor>, lưu idempotent vào SQLite, đẩy tin mới lên UI
 *    và gọi POST /api/chat/sync/ack theo mốc watermark.
 * 5. TUYỆT ĐỐI KHÔNG ghi nội dung tin nhắn hoặc JWT ra log.
 */
public class ServerChatSyncManager {

    private static final String META_LAST_PULL_SINCE = "last_pull_since_id";

    private final AgentConfig config;
    private volatile SqliteLocalChatStore localStore;
    private final HttpClient httpClient;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "peer-agent-chat-sync");
        t.setDaemon(true);
        return t;
    });

    private final AtomicInteger consecutiveUploadFailures = new AtomicInteger(0);
    private volatile long nextUploadAllowedAtMs = 0L;
    private volatile boolean running = false;

    private Consumer<Map<String, Object>> uiEventNotifier;
    private Consumer<String> eventLogger = System.out::println;

    public ServerChatSyncManager(AgentConfig config, SqliteLocalChatStore localStore) {
        this.config = config;
        this.localStore = localStore;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    public void setLocalStore(SqliteLocalChatStore localStore) {
        this.localStore = localStore;
    }

    public void setUiEventNotifier(Consumer<Map<String, Object>> uiEventNotifier) {
        this.uiEventNotifier = uiEventNotifier;
    }

    public void setEventLogger(Consumer<String> eventLogger) {
        this.eventLogger = eventLogger;
    }

    public void start() {
        if (running) return;
        running = true;
        long batchInterval = Math.max(500L, config.getChatBatchIntervalMs());
        long pullInterval = Math.max(1000L, config.getChatPullIntervalMs());

        scheduler.scheduleAtFixedRate(this::safeFlushOutgoingBatch, batchInterval, batchInterval, TimeUnit.MILLISECONDS);
        scheduler.scheduleAtFixedRate(this::safePullOfflineMessages, 1500L, pullInterval, TimeUnit.MILLISECONDS);
        log("[Chat-Sync] Khởi động bộ đồng bộ lô (chu kỳ=" + batchInterval + "ms, ngưỡng=" + config.getChatBatchSize()
                + " tin, kéo offline=" + pullInterval + "ms)");
    }

    /**
     * Gọi mỗi khi có tin gửi mới ghi vào SQLite Outbox: nếu đạt ngưỡng M tin thì kích hoạt gửi lô ngay.
     */
    public void onNewOutgoingMessage() {
        if (!config.isChatSyncEnabled() || localStore == null) return;
        Long userId = config.getCurrentUserId();
        String jwt = config.getCurrentJwtToken();
        if (userId == null || userId <= 0 || jwt == null || jwt.isBlank()) return;

        int unsynced = localStore.countUnsyncedOutgoing(userId);
        if (unsynced >= Math.max(1, config.getChatBatchSize())) {
            scheduler.execute(this::safeFlushOutgoingBatch);
        }
    }

    public void triggerImmediateSyncAndPull() {
        if (!config.isChatSyncEnabled()) return;
        scheduler.execute(() -> {
            safeFlushOutgoingBatch();
            safePullOfflineMessages();
        });
    }

    private void safeFlushOutgoingBatch() {
        try {
            flushOutgoingBatchNow();
        } catch (Throwable t) {
            log("[Chat-Sync] Lỗi tạm thời khi đồng bộ lô: " + t.getMessage());
        }
    }

    private void safePullOfflineMessages() {
        try {
            pullOfflineMessagesNow();
        } catch (Throwable t) {
            log("[Chat-Sync] Lỗi tạm thời khi kéo tin offline: " + t.getMessage());
        }
    }

    /**
     * Đồng bộ ngay tối đa một lô tin chưa đồng bộ (chỉ tin do currentUserId gửi).
     * Trả về số tin được server xác nhận thành công.
     */
    @SuppressWarnings("unchecked")
    public synchronized int flushOutgoingBatchNow() {
        if (!config.isChatSyncEnabled()) return 0;
        SqliteLocalChatStore store = this.localStore;
        Long userId = config.getCurrentUserId();
        String jwt = config.getCurrentJwtToken();
        if (store == null || userId == null || userId <= 0 || jwt == null || jwt.isBlank()) {
            return 0;
        }
        if (System.currentTimeMillis() < nextUploadAllowedAtMs) {
            return 0;
        }

        int fetchLimit = Math.min(100, Math.max(config.getChatBatchSize(), 20));
        List<LocalMessageRecord> batch = store.loadUnsyncedOutgoing(userId, fetchLimit);
        if (batch.isEmpty()) {
            return 0;
        }

        List<Map<String, Object>> payloadItems = new ArrayList<>(batch.size());
        for (LocalMessageRecord rec : batch) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clientMsgId", rec.clientMsgId());
            item.put("targetUserId", rec.partnerUserId());
            if (rec.conversationId() != null) item.put("conversationId", rec.conversationId());
            item.put("type", rec.msgType());
            item.put("body", rec.body());
            if (rec.mediaRef() != null) item.put("mediaRef", rec.mediaRef());
            if (rec.mediaSize() != null) item.put("mediaSize", rec.mediaSize());
            if (rec.mediaMime() != null) item.put("mediaMime", rec.mediaMime());
            if (rec.mediaSha256() != null) item.put("mediaSha256", rec.mediaSha256());
            item.put("sentAtEpochMs", rec.sentAt());
            payloadItems.add(item);
        }

        Map<String, Object> bodyMap = Map.of("messages", payloadItems);
        String jsonBody = JsonCodec.stringify(bodyMap);
        String url = config.getEffectiveServerBaseUrl() + "/api/chat/sync";

        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + jwt)
                    .timeout(Duration.ofSeconds(8))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = resp.statusCode();

            if (code == 200) {
                consecutiveUploadFailures.set(0);
                nextUploadAllowedAtMs = 0L;

                Map<String, Object> parsed = JsonCodec.parseObject(resp.body());
                List<Object> acceptedItems = (List<Object>) parsed.getOrDefault("acceptedItems", Collections.emptyList());
                List<Object> rejectedItems = (List<Object>) parsed.getOrDefault("rejectedItems", Collections.emptyList());

                int syncedCount = 0;
                for (Object obj : acceptedItems) {
                    if (obj instanceof Map<?, ?> m) {
                        String clientId = String.valueOf(m.get("clientMsgId"));
                        long serverId = asLong(m.get("serverId"), 0L);
                        long convId = asLong(m.get("conversationId"), 0L);
                        if (serverId > 0) {
                            store.markServerSynced(clientId, serverId, convId);
                            syncedCount++;
                        }
                    }
                }

                for (Object obj : rejectedItems) {
                    if (obj instanceof Map<?, ?> m) {
                        String clientId = String.valueOf(m.get("clientMsgId"));
                        String errCode = String.valueOf(m.get("code"));
                        if ("FORBIDDEN".equals(errCode) || "INVALID_UUID".equals(errCode)
                                || "INVALID_TARGET".equals(errCode) || "BODY_TOO_LONG".equals(errCode)
                                || "EMPTY_BODY".equals(errCode)) {
                            store.markSyncState(clientId, "FAILED_PERMANENT");
                        }
                    }
                }

                if (syncedCount > 0) {
                    log("[Chat-Sync ->] Đã đồng bộ lô " + syncedCount + " tin nhắn lên Server");
                    Map<String, Object> uiEvt = new LinkedHashMap<>();
                    uiEvt.put("type", "P2P_CHAT_BATCH_SYNCED");
                    uiEvt.put("syncedCount", syncedCount);
                    uiEvt.put("acceptedItems", acceptedItems);
                    notifyUi(uiEvt);
                }
                return syncedCount;
            } else if (code == 429 || code == 503 || code >= 500) {
                long retrySec = resp.headers().firstValue("Retry-After")
                        .map(v -> {
                            try { return Long.parseLong(v.trim()); } catch (Exception e) { return 2L; }
                        })
                        .orElse(0L);
                applyUploadBackoff(retrySec * 1000L);
                log("[Chat-Sync] Server phản hồi HTTP " + code + " -> giữ nguyên Outbox SQLite để thử lại sau");
            } else if (code == 401) {
                applyUploadBackoff(5000L);
                log("[Chat-Sync] JWT hết hạn hoặc chưa hợp lệ (HTTP 401), tạm hoãn đồng bộ");
            } else {
                applyUploadBackoff(4000L);
            }
        } catch (Exception e) {
            applyUploadBackoff(0L);
            log("[Chat-Sync] Mạng hoặc Server chưa sẵn sàng khi đồng bộ lô -> giữ nguyên SQLite để gửi lại");
        }
        return 0;
    }

    /**
     * Kéo tin nhắn chưa nhận từ Server (GET /api/chat/sync?since=<cursor>), lưu idempotent vào SQLite
     * và gửi ACK watermark (POST /api/chat/sync/ack) cho từng hội thoại.
     */
    @SuppressWarnings("unchecked")
    public synchronized int pullOfflineMessagesNow() {
        if (!config.isChatSyncEnabled()) return 0;
        SqliteLocalChatStore store = this.localStore;
        Long userId = config.getCurrentUserId();
        String jwt = config.getCurrentJwtToken();
        if (store == null || userId == null || userId <= 0 || jwt == null || jwt.isBlank()) {
            return 0;
        }

        long cursor = 0L;
        try {
            cursor = Long.parseLong(store.getMeta(META_LAST_PULL_SINCE, "0"));
        } catch (NumberFormatException ignored) {}

        int totalNewPulled = 0;
        boolean hasMore = true;
        int guardLoops = 0;
        Map<Long, Long> maxDeliveredByConv = new LinkedHashMap<>();

        while (hasMore && guardLoops < 10) {
            guardLoops++;
            String url = config.getEffectiveServerBaseUrl() + "/api/chat/sync?since=" + cursor + "&limit=100";
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("Authorization", "Bearer " + jwt)
                        .timeout(Duration.ofSeconds(8))
                        .GET()
                        .build();

                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() != 200) {
                    break;
                }

                Map<String, Object> parsed = JsonCodec.parseObject(resp.body());
                List<Object> msgs = (List<Object>) parsed.getOrDefault("messages", Collections.emptyList());
                List<Object> expired = (List<Object>) parsed.getOrDefault("expiredNotifications", Collections.emptyList());
                long nextSince = asLong(parsed.get("nextSinceId"), cursor);
                hasMore = Boolean.TRUE.equals(parsed.get("hasMore"));

                for (Object obj : msgs) {
                    if (!(obj instanceof Map<?, ?> m)) continue;
                    long serverId = asLong(m.get("id"), 0L);
                    long convId = asLong(m.get("conversationId"), 0L);
                    long senderId = asLong(m.get("senderId"), 0L);
                    long partnerId = asLong(m.get("partnerUserId"), 0L);
                    String clientMsgId = String.valueOf(m.get("clientMsgId"));
                    int msgType = (int) asLong(m.get("type"), 1L);
                    String body = m.get("body") != null ? String.valueOf(m.get("body")) : "";
                    String mediaRef = m.get("mediaRef") != null ? String.valueOf(m.get("mediaRef")) : null;
                    Long mediaSize = m.get("mediaSize") != null ? asLong(m.get("mediaSize"), 0L) : null;
                    String mediaMime = m.get("mediaMime") != null ? String.valueOf(m.get("mediaMime")) : null;
                    String mediaSha256 = m.get("mediaSha256") != null ? String.valueOf(m.get("mediaSha256")) : null;
                    long sentAt = asLong(m.get("sentAtEpochMs"), System.currentTimeMillis());

                    boolean insertedNew = store.upsertFromServer(
                            clientMsgId, serverId, convId, partnerId, senderId,
                            msgType, body, mediaRef, mediaSize, mediaMime, mediaSha256,
                            sentAt, userId
                    );

                    store.putMeta("conv_id:" + partnerId, String.valueOf(convId));
                    if (serverId > 0) {
                        maxDeliveredByConv.merge(convId, serverId, Math::max);
                    }

                    if (insertedNew) {
                        totalNewPulled++;
                        Map<String, Object> uiEvt = new LinkedHashMap<>();
                        uiEvt.put("type", "P2P_CHAT_OFFLINE_PULLED");
                        uiEvt.put("clientMsgId", clientMsgId);
                        uiEvt.put("messageId", clientMsgId);
                        uiEvt.put("serverId", serverId);
                        uiEvt.put("conversationId", convId);
                        uiEvt.put("senderUserId", senderId);
                        uiEvt.put("partnerUserId", partnerId);
                        uiEvt.put("fromMe", senderId == userId);
                        uiEvt.put("msgType", msgType);
                        uiEvt.put("content", body);
                        uiEvt.put("mediaRef", mediaRef);
                        uiEvt.put("mediaSize", mediaSize);
                        uiEvt.put("mediaMime", mediaMime);
                        uiEvt.put("mediaSha256", mediaSha256);
                        uiEvt.put("sentAt", sentAt);
                        notifyUi(uiEvt);
                    }
                }

                // Xử lý thông báo tin hết hạn TTL
                for (Object obj : expired) {
                    if (!(obj instanceof Map<?, ?> m)) continue;
                    String clientMsgId = String.valueOf(m.get("clientMsgId"));
                    store.markSyncState(clientMsgId, "EXPIRED");
                    Map<String, Object> expEvt = new LinkedHashMap<>();
                    expEvt.put("type", "P2P_CHAT_EXPIRED");
                    expEvt.put("clientMsgId", clientMsgId);
                    expEvt.put("conversationId", asLong(m.get("conversationId"), 0L));
                    expEvt.put("recipientUserId", asLong(m.get("recipientUserId"), 0L));
                    notifyUi(expEvt);
                }

                if (nextSince > cursor) {
                    cursor = nextSince;
                    store.putMeta(META_LAST_PULL_SINCE, String.valueOf(cursor));
                } else {
                    break;
                }
            } catch (Exception e) {
                break;
            }
        }

        // Gửi ACK mốc đã nhận cho các hội thoại vừa kéo tin
        for (Map.Entry<Long, Long> e : maxDeliveredByConv.entrySet()) {
            sendWatermarkAck(e.getKey(), e.getValue(), null);
        }

        if (totalNewPulled > 0) {
            log("[Chat-Sync <-] Đã kéo bù " + totalNewPulled + " tin nhắn offline từ Server và ACK mốc đã nhận");
        }
        return totalNewPulled;
    }

    public void sendWatermarkAck(long conversationId, Long deliveredMessageId, Long readMessageId) {
        if (!config.isChatSyncEnabled() || conversationId <= 0) return;
        String jwt = config.getCurrentJwtToken();
        if (jwt == null || jwt.isBlank()) return;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conversationId", conversationId);
        if (deliveredMessageId != null && deliveredMessageId > 0) {
            body.put("deliveredMessageId", deliveredMessageId);
        }
        if (readMessageId != null && readMessageId > 0) {
            body.put("readMessageId", readMessageId);
        }

        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(config.getEffectiveServerBaseUrl() + "/api/chat/sync/ack"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + jwt)
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.stringify(body), StandardCharsets.UTF_8))
                    .build();
            httpClient.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {}
    }

    private void applyUploadBackoff(long serverHintMs) {
        int fails = consecutiveUploadFailures.incrementAndGet();
        long expDelay = Math.min(30_000L, 1000L * (1L << Math.min(fails - 1, 5)));
        long delay = Math.max(serverHintMs, expDelay);
        nextUploadAllowedAtMs = System.currentTimeMillis() + delay;
    }

    private static long asLong(Object val, long def) {
        if (val instanceof Number n) return n.longValue();
        if (val != null) {
            try { return Long.parseLong(String.valueOf(val)); } catch (Exception ignored) {}
        }
        return def;
    }

    private void notifyUi(Map<String, Object> evt) {
        if (uiEventNotifier != null) uiEventNotifier.accept(evt);
    }

    private void log(String msg) {
        if (eventLogger != null) eventLogger.accept(msg);
    }

    public void stop() {
        running = false;
        scheduler.shutdownNow();
    }
}
