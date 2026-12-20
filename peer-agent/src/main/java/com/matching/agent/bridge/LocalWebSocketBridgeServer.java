package com.matching.agent.bridge;

import com.matching.agent.chat.TcpP2PChatManager;
import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.feature.TcpFileTransferManager;
import com.matching.agent.feature.UdpRealtimeAndReliableManager;
import com.matching.agent.storage.SqliteLocalChatStore;
import com.matching.agent.storage.SqliteLocalChatStore.LocalHistoryPage;
import com.matching.agent.storage.SqliteLocalChatStore.LocalMessageRecord;
import com.matching.agent.sync.ServerChatSyncManager;
import com.matching.agent.util.JsonCodec;
import com.matching.agent.util.SimpleJson;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * CẦU NỐI WEBSOCKET CỤC BỘ (REACT UI <-> JAVA 17 PEER AGENT)
 * Mở rộng Local-First:
 * - BIND_USER nhận thêm authToken (lưu chỉ trong RAM, tuyệt đối không ghi log) và gắn đúng file SQLite của userId.
 * - Hỗ trợ thêm lệnh: LOCAL_HISTORY_LOAD (đọc SQLite trước), CHAT_MARK_READ (mốc đã đọc), CHAT_SYNC_NOW.
 */
public class LocalWebSocketBridgeServer {

    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final long MAX_WS_FRAME_BYTES = 16L * 1024 * 1024;

    private final AgentConfig config;
    private final UdpDiscoveryPresenceManager discoveryManager;
    private final TcpP2PChatManager chatManager;
    private final TcpFileTransferManager fileManager;
    private final UdpRealtimeAndReliableManager udpManager;
    private volatile SqliteLocalChatStore localStore;
    private volatile ServerChatSyncManager syncManager;

    private final List<DataOutputStream> connectedUiClients = new CopyOnWriteArrayList<>();
    private final Map<DataOutputStream, Long> clientBoundUsers = new java.util.concurrent.ConcurrentHashMap<>();
    private final ExecutorService wsPool = Executors.newCachedThreadPool();

    private volatile boolean running = true;
    private ServerSocket wsServerSocket;
    private Consumer<String> eventLogger = System.out::println;

    public LocalWebSocketBridgeServer(
            AgentConfig config,
            UdpDiscoveryPresenceManager discoveryManager,
            TcpP2PChatManager chatManager,
            TcpFileTransferManager fileManager,
            UdpRealtimeAndReliableManager udpManager
    ) {
        this(config, discoveryManager, chatManager, fileManager, udpManager, null, null);
    }

    public LocalWebSocketBridgeServer(
            AgentConfig config,
            UdpDiscoveryPresenceManager discoveryManager,
            TcpP2PChatManager chatManager,
            TcpFileTransferManager fileManager,
            UdpRealtimeAndReliableManager udpManager,
            SqliteLocalChatStore localStore,
            ServerChatSyncManager syncManager
    ) {
        this.config = config;
        this.discoveryManager = discoveryManager;
        this.chatManager = chatManager;
        this.fileManager = fileManager;
        this.udpManager = udpManager;
        this.localStore = localStore;
        this.syncManager = syncManager;

        this.chatManager.setUiEventNotifier(this::broadcastEventToReact);
        this.fileManager.setUiEventNotifier(this::broadcastEventToReact);
        this.udpManager.setUiEventNotifier(this::broadcastEventToReact);
        if (this.syncManager != null) {
            this.syncManager.setUiEventNotifier(this::broadcastEventToReact);
        }
    }

    public void setEventLogger(Consumer<String> eventLogger) {
        this.eventLogger = eventLogger;
    }

    public void start() throws IOException {
        wsServerSocket = new ServerSocket();
        wsServerSocket.setReuseAddress(true);
        wsServerSocket.bind(new InetSocketAddress(config.getBindIp(), config.getWsBridgePort()));
        log("[WebSocket-Bridge] Cầu nối React <-> Peer Agent đang lắng nghe tại ws://"
                + config.getAdvertiseIp() + ":" + config.getWsBridgePort()
                + " (và ws://127.0.0.1:" + config.getWsBridgePort() + ")");

        Thread acceptThread = new Thread(() -> {
            while (running && !wsServerSocket.isClosed()) {
                try {
                    Socket socket = wsServerSocket.accept();
                    wsPool.submit(() -> handleBrowserWebSocketConnection(socket));
                } catch (IOException e) {
                    if (running) {
                        log("[WebSocket-Bridge] Lỗi accept: " + e.getMessage());
                    }
                }
            }
        }, "WS-Bridge-Acceptor-" + config.getWsBridgePort());
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void handleBrowserWebSocketConnection(Socket socket) {
        DataOutputStream out = null;
        try {
            socket.setTcpNoDelay(true);
            InputStream rawIn = socket.getInputStream();
            OutputStream rawOut = socket.getOutputStream();

            if (!performRfc6455Handshake(rawIn, rawOut)) {
                socket.close();
                return;
            }

            DataInputStream in = new DataInputStream(new BufferedInputStream(rawIn));
            out = new DataOutputStream(new BufferedOutputStream(rawOut));
            connectedUiClients.add(out);

            log("[WebSocket-Bridge] Giao diện React đã kết nối từ "
                    + socket.getInetAddress().getHostAddress() + ":" + socket.getPort());

            Map<String, Object> hello = new LinkedHashMap<>();
            hello.put("type", "AGENT_READY");
            hello.put("agentName", config.getAgentName());
            hello.put("lanIp", config.getAdvertiseIp());
            hello.put("tcpChatPort", config.getTcpChatPort());
            hello.put("tcpFilePort", config.getTcpFilePort());
            hello.put("udpPeerPort", config.getUdpPeerPort());
            hello.put("chatSyncEnabled", config.isChatSyncEnabled());
            sendWebSocketTextFrame(out, JsonCodec.stringify(hello));

            while (running && !socket.isClosed()) {
                String jsonText = readWebSocketTextFrame(in, out);
                if (jsonText == null) break;
                handleReactCommand(jsonText, out);
            }
        } catch (EOFException ignored) {
        } catch (Exception e) {
            // Trình duyệt F5 hoặc đóng tab
        } finally {
            if (out != null) {
                connectedUiClients.remove(out);
                clientBoundUsers.remove(out);
            }
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void handleReactCommand(String jsonText, DataOutputStream clientOut) {
        Map<String, String> cmd = SimpleJson.parseFlatJson(jsonText);
        String type = cmd.getOrDefault("type", "");

        switch (type) {
            case "BIND_USER" -> {
                Long userId = parseLongSafe(cmd.get("userId"), 0L);
                String username = cmd.getOrDefault("username", "user-" + userId);
                String authToken = cmd.get("authToken"); // Chỉ giữ trong RAM, tuyệt đối không ghi log
                if (userId > 0) {
                    Long busyOwnerId = null;
                    for (Map.Entry<DataOutputStream, Long> entry : clientBoundUsers.entrySet()) {
                        if (entry.getKey() != clientOut
                                && connectedUiClients.contains(entry.getKey())
                                && entry.getValue() != null
                                && !entry.getValue().equals(userId)) {
                            busyOwnerId = entry.getValue();
                            break;
                        }
                    }

                    if (busyOwnerId != null) {
                        log("[WebSocket-Bridge] Agent " + config.getAgentName() + " đang phục vụ userId="
                                + busyOwnerId + " -> Từ chối ghi đè bởi userId=" + userId);
                        Map<String, Object> busy = new LinkedHashMap<>();
                        busy.put("type", "AGENT_BUSY");
                        busy.put("agentName", config.getAgentName());
                        busy.put("boundUserId", busyOwnerId);
                        busy.put("requestedUserId", userId);
                        try {
                            sendWebSocketTextFrame(clientOut, JsonCodec.stringify(busy));
                        } catch (IOException ignored) {}
                        return;
                    }

                    clientBoundUsers.put(clientOut, userId);
                    Long previousUserId = config.getCurrentUserId();
                    config.setCurrentUserId(userId);
                    config.setCurrentUsername(username);
                    if (authToken != null && !authToken.isBlank()) {
                        config.setCurrentJwtToken(authToken);
                    }

                    if (!Objects.equals(previousUserId, userId)) {
                        chatManager.resetSessionsForUserSwitch();
                        discoveryManager.onLocalUserChanged(previousUserId, userId);
                        switchLocalStoreForUser(userId);
                    }

                    log("[WebSocket-Bridge] React gắn tài khoản userId=" + userId + " (" + username + ") vào " + config.getAgentName());
                    discoveryManager.registerPeerViaRest();
                    discoveryManager.broadcastLanPeerAnnounce();

                    if (syncManager != null && config.isChatSyncEnabled()) {
                        syncManager.triggerImmediateSyncAndPull();
                    }

                    Map<String, Object> bound = new LinkedHashMap<>();
                    bound.put("type", "AGENT_BOUND");
                    bound.put("agentName", config.getAgentName());
                    bound.put("userId", userId);
                    bound.put("username", username);
                    bound.put("chatSyncEnabled", config.isChatSyncEnabled());
                    try {
                        sendWebSocketTextFrame(clientOut, JsonCodec.stringify(bound));
                    } catch (IOException ignored) {}
                }
            }
            case "P2P_CHAT_SEND" -> {
                String messageId = cmd.getOrDefault("clientMsgId",
                        cmd.getOrDefault("messageId", UUID.randomUUID().toString()));
                Long conversationId = parseNullableLong(cmd.get("conversationId"));
                Long targetUserId = parseLongSafe(cmd.get("targetUserId"), 0L);
                String targetIp = cmd.getOrDefault("targetIp", "");
                int targetTcpPort = (int) parseLongSafe(cmd.get("targetTcpPort"), 0L);
                int msgType = (int) parseLongSafe(cmd.get("msgType"), 1L);
                String content = cmd.getOrDefault("content", "");
                String mediaRef = cmd.get("mediaRef");
                Long mediaSize = parseNullableLong(cmd.get("mediaSize"));
                String mediaMime = cmd.get("mediaMime");
                String mediaSha256 = cmd.get("mediaSha256");
                long sentAt = parseLongSafe(cmd.get("sentAt"), System.currentTimeMillis());

                chatManager.sendChatMessage(
                        messageId, conversationId, targetUserId, targetIp, targetTcpPort,
                        msgType, content, mediaRef, mediaSize, mediaMime, mediaSha256, sentAt
                );
            }
            case "LOCAL_HISTORY_LOAD" -> {
                long partnerUserId = parseLongSafe(cmd.get("partnerUserId"), 0L);
                Long beforeSentAt = parseNullableLong(cmd.get("beforeSentAt"));
                int limit = (int) parseLongSafe(cmd.get("limit"), 30L);
                long viewerId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;

                List<Map<String, Object>> msgMaps = new ArrayList<>();
                boolean hasMoreLocal = false;
                Long oldestSentAt = null;
                Long oldestServerId = null;

                SqliteLocalChatStore store = this.localStore;
                if (config.isChatSyncEnabled() && store != null && partnerUserId > 0) {
                    LocalHistoryPage page = store.loadLocalHistory(partnerUserId, beforeSentAt, limit);
                    for (LocalMessageRecord r : page.messages()) {
                        msgMaps.add(r.toUiMap(viewerId));
                    }
                    hasMoreLocal = page.hasMoreLocal();
                    oldestSentAt = page.oldestSentAt();
                    oldestServerId = page.oldestServerId();
                }

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("type", "LOCAL_HISTORY_RESULT");
                resp.put("partnerUserId", partnerUserId);
                resp.put("beforeSentAt", beforeSentAt);
                resp.put("messages", msgMaps);
                resp.put("hasMoreLocal", hasMoreLocal);
                resp.put("oldestSentAt", oldestSentAt);
                resp.put("oldestServerId", oldestServerId);
                try {
                    sendWebSocketTextFrame(clientOut, JsonCodec.stringify(resp));
                } catch (IOException ignored) {}
            }
            case "CHAT_MARK_READ" -> {
                Long partnerUserId = parseLongSafe(cmd.get("partnerUserId"), 0L);
                String targetIp = cmd.getOrDefault("targetIp", "");
                int targetTcpPort = (int) parseLongSafe(cmd.get("targetTcpPort"), 0L);
                Long conversationId = parseNullableLong(cmd.get("conversationId"));
                Long lastReadServerId = parseNullableLong(cmd.get("lastReadServerId"));
                String lastReadClientMsgId = cmd.getOrDefault("lastReadClientMsgId", "");

                chatManager.sendReadReceipt(
                        partnerUserId, targetIp, targetTcpPort,
                        conversationId, lastReadServerId, lastReadClientMsgId
                );
                if (syncManager != null && conversationId != null && conversationId > 0 && lastReadServerId != null) {
                    syncManager.sendWatermarkAck(conversationId, lastReadServerId, lastReadServerId);
                }
            }
            case "CHAT_SYNC_NOW" -> {
                if (syncManager != null && config.isChatSyncEnabled()) {
                    syncManager.triggerImmediateSyncAndPull();
                }
            }
            case "P2P_TYPING_UDP" -> {
                Long targetUserId = parseLongSafe(cmd.get("targetUserId"), 0L);
                String targetIp = cmd.getOrDefault("targetIp", "");
                int targetUdpPort = (int) parseLongSafe(cmd.get("targetUdpPort"), 0L);
                boolean typing = Boolean.parseBoolean(cmd.getOrDefault("typing", "false"));
                int charCount = (int) parseLongSafe(cmd.get("charCount"), 0L);

                udpManager.sendTypingIndicator(targetUserId, targetIp, targetUdpPort, typing, charCount);
            }
            case "P2P_RELIABLE_UDP_POKE" -> {
                Long targetUserId = parseLongSafe(cmd.get("targetUserId"), 0L);
                String targetIp = cmd.getOrDefault("targetIp", "");
                int targetUdpPort = (int) parseLongSafe(cmd.get("targetUdpPort"), 0L);
                String note = cmd.getOrDefault("note", "Poke P2P!");
                int lossRate = (int) parseLongSafe(cmd.get("simulatedLossPercent"), 0L);

                udpManager.sendReliableUdpMessage(targetUserId, targetIp, targetUdpPort, note, lossRate);
            }
            case "P2P_UDP_PING" -> {
                Long targetUserId = parseLongSafe(cmd.get("targetUserId"), 0L);
                String targetIp = cmd.getOrDefault("targetIp", "");
                int targetUdpPort = (int) parseLongSafe(cmd.get("targetUdpPort"), 0L);

                udpManager.sendUdpPing(targetUserId, targetIp, targetUdpPort);
            }
            case "P2P_FILE_SEND" -> {
                String transferId = cmd.getOrDefault("transferId", "");
                Long targetUserId = parseLongSafe(cmd.get("targetUserId"), 0L);
                String targetIp = cmd.getOrDefault("targetIp", "");
                int targetFilePort = (int) parseLongSafe(cmd.get("targetFilePort"), 0L);
                String fileName = cmd.getOrDefault("fileName", "file.bin");
                String mimeType = cmd.getOrDefault("mimeType", "application/octet-stream");
                String base64Data = cmd.getOrDefault("base64Data", "");
                int demoThrottleMs = (int) parseLongSafe(cmd.get("demoThrottleMs"), 0L);

                fileManager.startFileTransferFromBase64(
                        transferId, targetUserId, targetIp, targetFilePort,
                        fileName, mimeType, base64Data, demoThrottleMs
                );
            }
            case "P2P_FILE_PAUSE" -> fileManager.pauseTransfer(cmd.getOrDefault("transferId", ""));
            case "P2P_FILE_RESUME" -> fileManager.resumeTransfer(cmd.getOrDefault("transferId", ""));
            case "P2P_FILE_CANCEL" -> fileManager.cancelTransfer(cmd.getOrDefault("transferId", ""));
        }
    }

    private synchronized void switchLocalStoreForUser(Long userId) {
        if (!config.isChatSyncEnabled() || userId == null || userId <= 0) return;
        try {
            if (localStore != null) {
                localStore.close();
            }
            Path dbPath = resolveUserDbPath(config, userId);
            SqliteLocalChatStore nextStore = new SqliteLocalChatStore(dbPath);
            nextStore.open();
            this.localStore = nextStore;
            chatManager.setLocalStore(nextStore);
            if (syncManager != null) {
                syncManager.setLocalStore(nextStore);
            }
            log("[LocalStore] Đã mở kho SQLite cục bộ cho userId=" + userId + " tại " + dbPath.getFileName());
        } catch (Exception e) {
            log("[LocalStore] Không thể chuyển kho SQLite cho userId=" + userId + ": " + e.getMessage());
        }
    }

    public static Path resolveUserDbPath(AgentConfig config, Long userId) {
        String safeAgent = config.getAgentName().replaceAll("[^a-zA-Z0-9_-]", "_");
        long uid = userId != null ? userId : 0L;
        return Paths.get(config.getDataDir(), safeAgent, "chat-user-" + uid + ".db");
    }

    public void broadcastEventToReact(Map<String, Object> eventMap) {
        String json = JsonCodec.stringify(eventMap);
        for (DataOutputStream clientOut : connectedUiClients) {
            try {
                sendWebSocketTextFrame(clientOut, json);
            } catch (IOException e) {
                connectedUiClients.remove(clientOut);
            }
        }
    }

    private boolean performRfc6455Handshake(InputStream in, OutputStream out) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        String secWebSocketKey = null;
        String origin = null;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("sec-websocket-key:")) {
                secWebSocketKey = line.substring(line.indexOf(':') + 1).trim();
            } else if (lower.startsWith("origin:")) {
                origin = line.substring(line.indexOf(':') + 1).trim();
            }
        }
        if (secWebSocketKey == null) return false;
        if (!isAllowedOrigin(origin)) {
            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            return false;
        }

        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] hash = sha1.digest((secWebSocketKey + WEBSOCKET_GUID).getBytes(StandardCharsets.UTF_8));
        String acceptKey = Base64.getEncoder().encodeToString(hash);

        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptKey + "\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.UTF_8));
        out.flush();
        return true;
    }

    public static boolean isAllowedOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return true;
        }
        try {
            java.net.URI uri = java.net.URI.create(origin.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return false;
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            String lowerHost = host.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return false;
            }
            if ("localhost".equals(lowerHost) || "127.0.0.1".equals(lowerHost) || "::1".equals(lowerHost)) {
                return true;
            }
            if ("http".equals(lowerScheme)) {
                if (lowerHost.startsWith("192.168.") || lowerHost.startsWith("10.")) {
                    return true;
                }
                if (lowerHost.startsWith("172.")) {
                    String[] octets = lowerHost.split("\\.");
                    if (octets.length == 4) {
                        int second = Integer.parseInt(octets[1]);
                        return second >= 16 && second <= 31;
                    }
                }
            }
            return "https".equals(lowerScheme) && lowerHost.endsWith(".vercel.app");
        } catch (Exception e) {
            return false;
        }
    }

    private String readWebSocketTextFrame(DataInputStream in, DataOutputStream out) throws IOException {
        ByteArrayOutputStream fullMessage = new ByteArrayOutputStream();

        while (true) {
            int b0 = in.readUnsignedByte();
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;

            int b1 = in.readUnsignedByte();
            boolean masked = (b1 & 0x80) != 0;
            long payloadLen = b1 & 0x7F;

            if (payloadLen == 126) {
                payloadLen = in.readUnsignedShort();
            } else if (payloadLen == 127) {
                payloadLen = in.readLong();
            }

            if (payloadLen < 0 || payloadLen > MAX_WS_FRAME_BYTES) {
                throw new IOException("WS frame payload vượt ngưỡng cho phép: " + payloadLen);
            }

            byte[] maskKey = new byte[4];
            if (masked) {
                in.readFully(maskKey);
            }

            byte[] payload = new byte[(int) payloadLen];
            in.readFully(payload);

            if (masked) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= maskKey[i % 4];
                }
            }

            if (opcode == 0x8) return null;
            if (opcode == 0x9) {
                synchronized (out) {
                    out.writeByte(0x8A);
                    out.writeByte(payload.length);
                    out.write(payload);
                    out.flush();
                }
                if (fullMessage.size() == 0) return "";
                continue;
            }
            if (opcode == 0xA) {
                if (fullMessage.size() == 0) return "";
                continue;
            }

            fullMessage.write(payload);
            if (fin) break;
        }

        return fullMessage.toString(StandardCharsets.UTF_8);
    }

    private void sendWebSocketTextFrame(DataOutputStream out, String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.writeByte(0x81);
            if (data.length <= 125) {
                out.writeByte(data.length);
            } else if (data.length <= 65535) {
                out.writeByte(126);
                out.writeShort(data.length);
            } else {
                out.writeByte(127);
                out.writeLong(data.length);
            }
            out.write(data);
            out.flush();
        }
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

    private void log(String msg) {
        if (eventLogger != null) eventLogger.accept(msg);
    }

    public void stop() {
        running = false;
        wsPool.shutdownNow();
        try {
            if (wsServerSocket != null) wsServerSocket.close();
        } catch (Exception ignored) {}
    }
}
