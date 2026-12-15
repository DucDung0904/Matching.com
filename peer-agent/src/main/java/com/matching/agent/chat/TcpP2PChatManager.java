package com.matching.agent.chat;

import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager.PeerEndpoint;
import com.matching.agent.storage.SqliteLocalChatStore;
import com.matching.agent.storage.SqliteLocalChatStore.LocalMessageRecord;
import com.matching.agent.sync.ServerChatSyncManager;
import com.matching.agent.util.SimpleJson;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * GĐ4 + LOCAL-FIRST OUTBOX - QUẢN LÝ KẾT NỐI CHAT P2P TRỰC TIẾP BẰNG TCP SOCKET
 * Nâng cấp:
 * 1. OUTBOX-FIRST (SQLite): Ghi tin nhắn gửi đi vào SQLite cục bộ TRƯỚC khi gửi TCP P2P;
 *    nếu Peer Agent sập giữa lúc outbox và sync hoặc rớt mạng, khởi động lại sẽ gửi bù không mất tin.
 * 2. Backoff lũy tiến cho Outbox P2P cho đến khi nhận khung TYPE_CHAT_ACK.
 * 3. Khung TCP tương thích ngược 100%: giữ Header 7B 'MP', bổ sung trường clientMsgId (UUID),
 *    conversationId, sentAt, msgType, mediaRef và frame TYPE_READ_RECEIPT (0x04) theo mốc.
 * 4. Bên nhận lưu idempotent vào SQLite (sync_state='SYNCED' - chỉ người gửi đồng bộ lên server).
 * 5. TUYỆT ĐỐI KHÔNG ghi nội dung tin nhắn ra log.
 */
public class TcpP2PChatManager {

    public record PendingChatMessage(
            String messageId,
            Long targetUserId,
            String targetIp,
            int targetTcpPort,
            String content,
            long queuedAt
    ) {}

    private static class PeerTcpSession implements Closeable {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;
        final String remoteEndpoint;
        final String remoteIp;
        final int remotePort;

        PeerTcpSession(Socket socket) throws IOException {
            this.socket = socket;
            this.socket.setTcpNoDelay(true);
            this.socket.setKeepAlive(true);
            this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 65536));
            this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 65536));
            this.remoteIp = socket.getInetAddress().getHostAddress();
            this.remotePort = socket.getPort();
            this.remoteEndpoint = this.remoteIp + ":" + this.remotePort;
        }

        boolean isAlive() {
            return socket != null && socket.isConnected() && !socket.isClosed()
                    && !socket.isInputShutdown() && !socket.isOutputShutdown();
        }

        @Override
        public void close() {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private static final int MAX_DEDUP_CACHE_SIZE = 2000;

    private final AgentConfig config;
    private final UdpDiscoveryPresenceManager discoveryManager;
    private final ExecutorService connectionPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "p2p-outbox-retry");
        t.setDaemon(true);
        return t;
    });

    private final Map<Long, PeerTcpSession> activeSessions = new ConcurrentHashMap<>();
    // Hàng đợi RAM dự phòng khi chatSyncEnabled=false hoặc chưa gắn SQLite store (giữ tương thích cũ)
    private final Map<Long, Queue<PendingChatMessage>> legacyOfflineQueues = new ConcurrentHashMap<>();

    private final Set<String> seenMessageIds = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_DEDUP_CACHE_SIZE;
                }
            })
    );

    private volatile SqliteLocalChatStore localStore;
    private volatile ServerChatSyncManager syncManager;
    private volatile boolean running = true;
    private ServerSocket serverSocket;
    private Consumer<Map<String, Object>> uiEventNotifier;
    private Consumer<String> eventLogger = System.out::println;

    public TcpP2PChatManager(AgentConfig config, UdpDiscoveryPresenceManager discoveryManager) {
        this.config = config;
        this.discoveryManager = discoveryManager;

        this.discoveryManager.setOnPeerOnlineListener((peerUserId, endpoint) -> {
            flushOutboxForPeer(peerUserId, endpoint.lanIp(), endpoint.tcpChatPort());
        });
    }

    public void setLocalStore(SqliteLocalChatStore localStore) {
        this.localStore = localStore;
    }

    public void setSyncManager(ServerChatSyncManager syncManager) {
        this.syncManager = syncManager;
    }

    public void setUiEventNotifier(Consumer<Map<String, Object>> uiEventNotifier) {
        this.uiEventNotifier = uiEventNotifier;
    }

    public void setEventLogger(Consumer<String> eventLogger) {
        this.eventLogger = eventLogger;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(config.getBindIp(), config.getTcpChatPort()));
        log("[GĐ4 TCP-Chat] P2P TCP Chat ServerSocket đang lắng nghe tại "
                + config.getBindIp() + ":" + config.getTcpChatPort());

        Thread acceptThread = new Thread(() -> {
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    PeerTcpSession session = new PeerTcpSession(clientSocket);
                    log("[GĐ4 TCP-Handshake] Chấp nhận kết nối P2P TCP mới từ Peer " + session.remoteEndpoint);
                    connectionPool.submit(() -> handleSessionReadLoop(session, null));
                } catch (IOException e) {
                    if (running) {
                        log("[GĐ4 TCP-Chat] Lỗi accept kết nối: " + e.getMessage());
                    }
                }
            }
        }, "P2P-TCP-Chat-Acceptor-" + config.getTcpChatPort());
        acceptThread.setDaemon(true);
        acceptThread.start();

        retryScheduler.scheduleAtFixedRate(this::retryDueOutboxMessages, 1, 1, TimeUnit.SECONDS);
    }

    public void resetSessionsForUserSwitch() {
        for (Map.Entry<Long, PeerTcpSession> entry : activeSessions.entrySet()) {
            PeerTcpSession s = activeSessions.remove(entry.getKey());
            if (s != null) {
                s.close();
            }
        }
    }

    private boolean isSelfTcpTarget(String targetIp, int targetPort) {
        if (targetPort != config.getTcpChatPort()) return false;
        return Objects.equals(targetIp, config.getAdvertiseIp())
                || "127.0.0.1".equals(targetIp)
                || "localhost".equalsIgnoreCase(targetIp);
    }

    /**
     * API tương thích ngược cho các script benchmark/verify cũ.
     */
    public void sendChatMessage(String messageId, Long targetUserId, String hintIp, int hintPort, String content) {
        sendChatMessage(
                messageId,
                null,
                targetUserId,
                hintIp,
                hintPort,
                1,
                content,
                null,
                null,
                null,
                null,
                System.currentTimeMillis()
        );
    }

    /**
     * Gửi tin nhắn P2P theo kiến trúc OUTBOX-FIRST:
     * 1. Chuẩn hóa clientMsgId (UUID).
     * 2. Ghi bền vững vào SQLite Local Store TRƯỚC khi gửi qua TCP.
     * 3. Thử đường nhanh P2P TCP; nếu lỗi hoặc chưa ACK -> đánh dấu backoff để retry và sync lô lên Server.
     */
    public String sendChatMessage(
            String requestedClientMsgId,
            Long conversationId,
            Long targetUserId,
            String hintIp,
            int hintPort,
            int msgType,
            String content,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAt
    ) {
        Long myId = config.getCurrentUserId();
        if (targetUserId == null || targetUserId <= 0 || (myId != null && targetUserId.equals(myId))) {
            return requestedClientMsgId;
        }

        String clientMsgId = ensureUuid(requestedClientMsgId);
        long effectiveSentAt = sentAt > 0 ? sentAt : System.currentTimeMillis();
        SqliteLocalChatStore store = this.localStore;

        // BƯỚC 1: Ghi OUTBOX vào SQLite cục bộ TRƯỚC khi chạm vào socket TCP
        if (config.isChatSyncEnabled() && store != null && myId != null && myId > 0) {
            store.insertOutgoingOutbox(
                    clientMsgId, conversationId, targetUserId, myId,
                    msgType, content, mediaRef, mediaSize, mediaMime, mediaSha256,
                    effectiveSentAt, hintIp, hintPort
            );
            ServerChatSyncManager sync = this.syncManager;
            if (sync != null) {
                sync.onNewOutgoingMessage();
            }
        }

        // BƯỚC 2: Đường giao nhanh P2P TCP
        boolean sentOverSocket = attemptDirectP2PSend(
                clientMsgId, conversationId, targetUserId, hintIp, hintPort,
                msgType, content, mediaRef, effectiveSentAt
        );

        if (!sentOverSocket) {
            discoveryManager.invalidatePeerCache(targetUserId);
            if (config.isChatSyncEnabled() && store != null) {
                store.markP2PQueuedWithBackoff(clientMsgId, config.getP2pRetryBaseMs(), config.getP2pRetryMaxMs());
            } else {
                PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(targetUserId, hintIp, hintPort);
                Queue<PendingChatMessage> queue = legacyOfflineQueues.computeIfAbsent(
                        targetUserId, k -> new ConcurrentLinkedQueue<>());
                queue.add(new PendingChatMessage(clientMsgId, targetUserId, ep.lanIp(), ep.tcpChatPort(), content, effectiveSentAt));
            }

            log("[GĐ4 Offline-Outbox] Peer userId=" + targetUserId
                    + " chưa kết nối P2P trực tiếp -> giữ tin " + clientMsgId + " trong Outbox để gửi lại + sync Server");

            Map<String, Object> evt = new LinkedHashMap<>();
            evt.put("type", "P2P_CHAT_QUEUED_OFFLINE");
            evt.put("messageId", clientMsgId);
            evt.put("clientMsgId", clientMsgId);
            evt.put("targetUserId", targetUserId);
            notifyUi(evt);
        }

        return clientMsgId;
    }

    /**
     * Gửi dấu "đã đọc" theo mốc (TYPE_READ_RECEIPT = 0x04), không gửi theo từng tin nhắn.
     */
    public void sendReadReceipt(
            Long targetUserId,
            String hintIp,
            int hintPort,
            Long conversationId,
            Long lastReadServerId,
            String lastReadClientMsgId
    ) {
        Long myId = config.getCurrentUserId();
        if (targetUserId == null || targetUserId <= 0 || myId == null || myId <= 0) return;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("readerUserId", myId);
        payload.put("targetUserId", targetUserId);
        if (conversationId != null && conversationId > 0) payload.put("conversationId", conversationId);
        if (lastReadServerId != null && lastReadServerId > 0) payload.put("lastReadServerId", lastReadServerId);
        if (lastReadClientMsgId != null && !lastReadClientMsgId.isBlank()) {
            payload.put("lastReadClientMsgId", lastReadClientMsgId);
        }
        payload.put("readAt", System.currentTimeMillis());

        try {
            PeerTcpSession session = activeSessions.get(targetUserId);
            if (session == null || !session.isAlive()) {
                PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(targetUserId, hintIp, hintPort);
                if (!ep.online() || isSelfTcpTarget(ep.lanIp(), ep.tcpChatPort())) {
                    return;
                }
                session = getOrCreateSession(targetUserId, ep.lanIp(), ep.tcpChatPort());
            }
            TcpChatFrameCodec.writeFrame(session.out, TcpChatFrameCodec.TYPE_READ_RECEIPT, SimpleJson.toJson(payload));
        } catch (IOException ignored) {
            // Không chặn luồng chính nếu đối phương đang offline; mốc đã đọc vẫn đồng bộ qua /api/chat/sync/ack
        }
    }

    private boolean attemptDirectP2PSend(
            String clientMsgId,
            Long conversationId,
            Long targetUserId,
            String hintIp,
            int hintPort,
            int msgType,
            String content,
            String mediaRef,
            long sentAt
    ) {
        PeerTcpSession existingSession = activeSessions.get(targetUserId);
        if (existingSession != null && existingSession.isAlive()) {
            if (tryWriteChatFrame(existingSession, clientMsgId, conversationId, targetUserId, msgType, content, mediaRef, sentAt)) {
                return true;
            }
            activeSessions.remove(targetUserId, existingSession);
            existingSession.close();
            discoveryManager.invalidatePeerCache(targetUserId);
        }

        PeerEndpoint endpoint = discoveryManager.resolvePeerEndpoint(targetUserId, hintIp, hintPort);
        String targetIp = endpoint.lanIp();
        int targetPort = endpoint.tcpChatPort();

        if (targetIp == null || targetIp.isBlank() || targetPort <= 0 || isSelfTcpTarget(targetIp, targetPort)) {
            return false;
        }
        return tryConnectAndSend(clientMsgId, conversationId, targetUserId, targetIp, targetPort, msgType, content, mediaRef, sentAt);
    }

    private boolean tryConnectAndSend(
            String clientMsgId,
            Long conversationId,
            Long targetUserId,
            String targetIp,
            int targetPort,
            int msgType,
            String content,
            String mediaRef,
            long sentAt
    ) {
        try {
            PeerTcpSession session = getOrCreateSession(targetUserId, targetIp, targetPort);
            return tryWriteChatFrame(session, clientMsgId, conversationId, targetUserId, msgType, content, mediaRef, sentAt);
        } catch (IOException e) {
            PeerTcpSession broken = activeSessions.remove(targetUserId);
            if (broken != null) broken.close();
            return false;
        }
    }

    private boolean tryWriteChatFrame(
            PeerTcpSession session,
            String clientMsgId,
            Long conversationId,
            Long targetUserId,
            int msgType,
            String content,
            String mediaRef,
            long sentAt
    ) {
        try {
            Long myUserId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;
            String myUsername = config.getCurrentUsername() != null ? config.getCurrentUsername() : "Peer";

            Map<String, Object> payloadMap = new LinkedHashMap<>();
            // Giữ trường cũ tương thích ngược + thêm trường mới chuẩn Local-First
            payloadMap.put("messageId", clientMsgId);
            payloadMap.put("clientMsgId", clientMsgId);
            if (conversationId != null && conversationId > 0) {
                payloadMap.put("conversationId", conversationId);
            }
            payloadMap.put("senderUserId", myUserId);
            payloadMap.put("senderUsername", myUsername);
            payloadMap.put("senderIp", config.getAdvertiseIp());
            payloadMap.put("senderTcpPort", config.getTcpChatPort());
            payloadMap.put("targetUserId", targetUserId);
            payloadMap.put("msgType", msgType);
            payloadMap.put("content", content != null ? content : "");
            if (mediaRef != null && !mediaRef.isBlank()) {
                payloadMap.put("mediaRef", mediaRef);
            }
            payloadMap.put("sentAt", sentAt);
            payloadMap.put("timestamp", sentAt);

            String jsonPayload = SimpleJson.toJson(payloadMap);
            TcpChatFrameCodec.writeFrame(session.out, TcpChatFrameCodec.TYPE_CHAT_MESSAGE, jsonPayload);

            log("[GĐ4 TCP-Chat ->] Đã gửi khung TYPE_CHAT_MESSAGE (msgId=" + clientMsgId
                    + ", " + jsonPayload.length() + "B JSON) tới " + session.remoteEndpoint);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private synchronized PeerTcpSession getOrCreateSession(Long targetUserId, String targetIp, int targetPort) throws IOException {
        PeerTcpSession existing = activeSessions.get(targetUserId);
        if (existing != null && existing.isAlive()) {
            return existing;
        }

        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(targetIp, targetPort), 1800);
        PeerTcpSession session = new PeerTcpSession(socket);
        activeSessions.put(targetUserId, session);

        log("[GĐ4 TCP-3Way-Handshake] Đã thiết lập kết nối TCP P2P trực tiếp tới Peer userId="
                + targetUserId + " tại " + targetIp + ":" + targetPort);

        connectionPool.submit(() -> handleSessionReadLoop(session, targetUserId));
        return session;
    }

    private void handleSessionReadLoop(PeerTcpSession session, Long knownPartnerId) {
        Long partnerId = knownPartnerId;
        try {
            while (running && session.isAlive()) {
                TcpChatFrameCodec.TcpFrame frame = TcpChatFrameCodec.readFrame(session.in);
                Map<String, String> data = SimpleJson.parseFlatJson(frame.jsonPayload());

                if (frame.type() == TcpChatFrameCodec.TYPE_CHAT_MESSAGE) {
                    String msgId = data.getOrDefault("clientMsgId",
                            data.getOrDefault("messageId", UUID.randomUUID().toString()));
                    Long senderUserId = parseLongSafe(data.get("senderUserId"), 0L);
                    Long targetUserId = parseLongSafe(data.get("targetUserId"), 0L);
                    Long convId = parseNullableLong(data.get("conversationId"));
                    int msgType = (int) parseLongSafe(data.get("msgType"), 1L);
                    String senderUsername = data.getOrDefault("senderUsername", "Peer");
                    String senderIp = data.getOrDefault("senderIp", session.remoteIp);
                    String content = data.getOrDefault("content", "");
                    String mediaRef = data.get("mediaRef");
                    long sentAt = parseLongSafe(data.get("sentAt"),
                            parseLongSafe(data.get("timestamp"), System.currentTimeMillis()));
                    Long myUserId = config.getCurrentUserId();

                    if (senderUserId > 0 && (myUserId == null || !senderUserId.equals(myUserId))) {
                        partnerId = senderUserId;
                        activeSessions.putIfAbsent(senderUserId, session);
                    }

                    // 1. Luôn gửi trả khung biên nhận TYPE_CHAT_ACK (kể cả khi tin là bản phát lại)
                    Map<String, Object> ackPayload = new LinkedHashMap<>();
                    ackPayload.put("messageId", msgId);
                    ackPayload.put("clientMsgId", msgId);
                    if (convId != null && convId > 0) ackPayload.put("conversationId", convId);
                    ackPayload.put("ackFromUserId", myUserId != null ? myUserId : 0L);
                    ackPayload.put("deliveredAt", System.currentTimeMillis());
                    ackPayload.put("status", "DELIVERED_DIRECT_TCP");
                    TcpChatFrameCodec.writeFrame(session.out, TcpChatFrameCodec.TYPE_CHAT_ACK, SimpleJson.toJson(ackPayload));

                    if (myUserId != null && senderUserId.equals(myUserId)) {
                        continue;
                    }
                    if (targetUserId > 0 && myUserId != null && !targetUserId.equals(myUserId)) {
                        continue;
                    }

                    // 2. Lưu idempotent vào SQLite cục bộ bên nhận (sync_state='SYNCED' vì chỉ người gửi đồng bộ lên server)
                    boolean isNewInStore = true;
                    SqliteLocalChatStore store = this.localStore;
                    if (config.isChatSyncEnabled() && store != null) {
                        isNewInStore = store.upsertIncomingP2P(
                                msgId, convId, senderUserId, msgType, content,
                                mediaRef, null, null, null, sentAt
                        );
                    }

                    String dedupKey = senderUserId + ":" + msgId;
                    boolean isNewInRam = seenMessageIds.add(dedupKey);
                    if (!isNewInStore || !isNewInRam) {
                        log("[GĐ4 TCP-Dedup] Bỏ qua tin trùng lặp msgId=" + msgId + " từ userId=" + senderUserId);
                        continue;
                    }

                    log("[GĐ4 TCP-Chat <-] Nhận khung TYPE_CHAT_MESSAGE (msgId=" + msgId
                            + ", " + frame.totalFrameBytes() + "B) từ userId=" + senderUserId);

                    Map<String, Object> uiEvent = new LinkedHashMap<>();
                    uiEvent.put("type", "P2P_CHAT_RECEIVED");
                    uiEvent.put("messageId", msgId);
                    uiEvent.put("clientMsgId", msgId);
                    if (convId != null) uiEvent.put("conversationId", convId);
                    uiEvent.put("senderUserId", senderUserId);
                    uiEvent.put("targetUserId", targetUserId);
                    uiEvent.put("senderUsername", senderUsername);
                    uiEvent.put("senderIp", senderIp);
                    uiEvent.put("msgType", msgType);
                    if (mediaRef != null) uiEvent.put("mediaRef", mediaRef);
                    uiEvent.put("sentAt", sentAt);
                    uiEvent.put("frameLength", frame.totalFrameBytes());
                    uiEvent.put("content", content);
                    notifyUi(uiEvent);

                } else if (frame.type() == TcpChatFrameCodec.TYPE_CHAT_ACK) {
                    String msgId = data.getOrDefault("clientMsgId", data.getOrDefault("messageId", ""));
                    SqliteLocalChatStore store = this.localStore;
                    if (config.isChatSyncEnabled() && store != null && !msgId.isBlank()) {
                        store.markP2PDelivered(msgId);
                    }
                    log("[GĐ4 TCP-ACK <-] Nhận khung TYPE_CHAT_ACK cho msgId=" + msgId + " từ " + session.remoteEndpoint);

                    Map<String, Object> uiEvent = new LinkedHashMap<>();
                    uiEvent.put("type", "P2P_CHAT_ACK");
                    uiEvent.put("messageId", msgId);
                    uiEvent.put("clientMsgId", msgId);
                    uiEvent.put("status", "DELIVERED_DIRECT_TCP");
                    notifyUi(uiEvent);

                } else if (frame.type() == TcpChatFrameCodec.TYPE_READ_RECEIPT) {
                    Long readerUserId = parseLongSafe(data.get("readerUserId"), 0L);
                    Long convId = parseNullableLong(data.get("conversationId"));
                    Long lastReadServerId = parseNullableLong(data.get("lastReadServerId"));
                    String lastReadClientMsgId = data.getOrDefault("lastReadClientMsgId", "");

                    SqliteLocalChatStore store = this.localStore;
                    if (config.isChatSyncEnabled() && store != null && readerUserId > 0 && lastReadServerId != null) {
                        store.putMeta("partner_read:" + readerUserId, String.valueOf(lastReadServerId));
                    }

                    Map<String, Object> uiEvent = new LinkedHashMap<>();
                    uiEvent.put("type", "P2P_READ_RECEIPT");
                    uiEvent.put("readerUserId", readerUserId);
                    if (convId != null) uiEvent.put("conversationId", convId);
                    if (lastReadServerId != null) uiEvent.put("lastReadServerId", lastReadServerId);
                    uiEvent.put("lastReadClientMsgId", lastReadClientMsgId);
                    notifyUi(uiEvent);
                }
            }
        } catch (EOFException e) {
            log("[GĐ4 TCP-FIN] Peer " + session.remoteEndpoint + " đã đóng kết nối TCP.");
        } catch (Throwable e) {
            if (running) {
                log("[GĐ4 TCP-Disconnect] Kết nối TCP với " + session.remoteEndpoint + " bị ngắt: " + e.getMessage());
            }
        } finally {
            if (partnerId != null) {
                activeSessions.remove(partnerId, session);
            }
            session.close();
        }
    }

    private void retryDueOutboxMessages() {
        SqliteLocalChatStore store = this.localStore;
        if (config.isChatSyncEnabled() && store != null) {
            try {
                List<LocalMessageRecord> due = store.loadDueOutboxMessages(System.currentTimeMillis(), 30);
                for (LocalMessageRecord rec : due) {
                    PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(
                            rec.partnerUserId(), rec.targetIpHint(), rec.targetPortHint());
                    boolean ok = ep.online()
                            && !isSelfTcpTarget(ep.lanIp(), ep.tcpChatPort())
                            && tryConnectAndSend(
                            rec.clientMsgId(), rec.conversationId(), rec.partnerUserId(),
                            ep.lanIp(), ep.tcpChatPort(), rec.msgType(), rec.body(), rec.mediaRef(), rec.sentAt());
                    if (!ok) {
                        store.markP2PQueuedWithBackoff(rec.clientMsgId(), config.getP2pRetryBaseMs(), config.getP2pRetryMaxMs());
                    }
                }
            } catch (Throwable ignored) {}
            return;
        }

        // Nhánh dự phòng khi chatSyncEnabled=false
        for (Map.Entry<Long, Queue<PendingChatMessage>> entry : legacyOfflineQueues.entrySet()) {
            Long targetUserId = entry.getKey();
            Queue<PendingChatMessage> queue = entry.getValue();
            if (queue.isEmpty()) continue;
            PendingChatMessage head = queue.peek();
            if (head != null) {
                PeerEndpoint latest = discoveryManager.resolvePeerEndpoint(
                        targetUserId, head.targetIp(), head.targetTcpPort());
                if (latest.online()) {
                    flushOutboxForPeer(targetUserId, latest.lanIp(), latest.tcpChatPort());
                }
            }
        }
    }

    private synchronized void flushOutboxForPeer(Long targetUserId, String targetIp, int targetPort) {
        if (isSelfTcpTarget(targetIp, targetPort)) return;
        SqliteLocalChatStore store = this.localStore;
        if (config.isChatSyncEnabled() && store != null) {
            try {
                List<LocalMessageRecord> pending = store.loadPendingOutboxForPartner(targetUserId, 50);
                for (LocalMessageRecord rec : pending) {
                    boolean ok = tryConnectAndSend(
                            rec.clientMsgId(), rec.conversationId(), targetUserId,
                            targetIp, targetPort, rec.msgType(), rec.body(), rec.mediaRef(), rec.sentAt());
                    if (!ok) {
                        store.markP2PQueuedWithBackoff(rec.clientMsgId(), config.getP2pRetryBaseMs(), config.getP2pRetryMaxMs());
                        break;
                    }
                }
            } catch (Throwable ignored) {}
            return;
        }

        Queue<PendingChatMessage> queue = legacyOfflineQueues.get(targetUserId);
        if (queue == null || queue.isEmpty()) return;
        while (!queue.isEmpty()) {
            PendingChatMessage msg = queue.peek();
            boolean ok = tryConnectAndSend(msg.messageId(), null, targetUserId, targetIp, targetPort, 1, msg.content(), null, msg.queuedAt());
            if (ok) {
                queue.poll();
            } else {
                break;
            }
        }
    }

    public static String ensureUuid(String candidate) {
        if (candidate != null && !candidate.isBlank()) {
            try {
                return UUID.fromString(candidate.trim()).toString();
            } catch (IllegalArgumentException ignored) {
                // Tạo UUID tất định (v3) từ chuỗi cũ nếu caller cũ truyền "msg-..."
                return UUID.nameUUIDFromBytes(candidate.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            }
        }
        return UUID.randomUUID().toString();
    }

    private static long parseLongSafe(String raw, long def) {
        if (raw == null || raw.isBlank()) return def;
        try { return Long.parseLong(raw.trim()); } catch (Exception e) { return def; }
    }

    private static Long parseNullableLong(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            long v = Long.parseLong(raw.trim());
            return v > 0 ? v : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void notifyUi(Map<String, Object> event) {
        if (uiEventNotifier != null) {
            uiEventNotifier.accept(event);
        }
    }

    private void log(String msg) {
        if (eventLogger != null) eventLogger.accept(msg);
    }

    public void stop() {
        running = false;
        retryScheduler.shutdownNow();
        connectionPool.shutdownNow();
        for (PeerTcpSession s : activeSessions.values()) {
            s.close();
        }
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {}
    }
}
