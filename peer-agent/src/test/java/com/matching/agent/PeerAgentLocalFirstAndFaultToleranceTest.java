package com.matching.agent;

import com.matching.agent.chat.TcpP2PChatManager;
import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.storage.SqliteLocalChatStore;
import com.matching.agent.storage.SqliteLocalChatStore.LocalHistoryPage;
import com.matching.agent.sync.ServerChatSyncManager;
import com.matching.agent.util.JsonCodec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Bộ kiểm thử Chịu Lỗi & Local-First & E2E 2 Peer Agent (SQLite + Outbox + TCP P2P + Batch Sync):
 * 1. Gửi nhận trực tiếp P2P qua TCP Framing + ACK + Read Receipt + Sync lô idempotent.
 * 2. Kill Peer Agent GIỮA Outbox và Sync -> khởi động lại trên cùng SQLite -> 0 mất tin, 0 trùng tin.
 * 3. Lỗi tạm thời Server (503 Backpressure, 500 DB error), gửi lặp lại cùng lô 2 lần, mất ACK P2P -> 0 mất, 0 trùng.
 * 4. Bên nhận Offline hoàn toàn -> bên gửi sync lên Server -> bên nhận bật lại / thiết bị mới kéo bù đủ & đúng thứ tự.
 */
class PeerAgentLocalFirstAndFaultToleranceTest {

    @TempDir
    Path tempDir;

    private MockChatSyncServer mockServer;

    @BeforeEach
    void startMockServer() throws Exception {
        mockServer = new MockChatSyncServer();
        mockServer.start();
    }

    @AfterEach
    void stopMockServer() {
        if (mockServer != null) mockServer.stop();
    }

    @Test
    void directP2POutboxAckReadReceiptAndBatchSync() throws Exception {
        int portA = findFreePort();
        int portB = findFreePort();

        AgentConfig cfgA = buildConfig("AgentA", 1L, "userA", portA, mockServer.baseUrl());
        AgentConfig cfgB = buildConfig("AgentB", 2L, "userB", portB, mockServer.baseUrl());

        try (SqliteLocalChatStore storeA = new SqliteLocalChatStore(tempDir.resolve("a1.db"));
             SqliteLocalChatStore storeB = new SqliteLocalChatStore(tempDir.resolve("b1.db"))) {
            storeA.open();
            storeB.open();

            UdpDiscoveryPresenceManager discA = new UdpDiscoveryPresenceManager(cfgA);
            UdpDiscoveryPresenceManager discB = new UdpDiscoveryPresenceManager(cfgB);
            TcpP2PChatManager chatA = new TcpP2PChatManager(cfgA, discA);
            TcpP2PChatManager chatB = new TcpP2PChatManager(cfgB, discB);
            ServerChatSyncManager syncA = new ServerChatSyncManager(cfgA, storeA);

            chatA.setLocalStore(storeA);
            chatA.setSyncManager(syncA);
            chatB.setLocalStore(storeB);

            CountDownLatch bReceivedLatch = new CountDownLatch(10);
            CountDownLatch aAckLatch = new CountDownLatch(10);
            CountDownLatch aReadReceiptLatch = new CountDownLatch(1);

            chatB.setUiEventNotifier(evt -> {
                if ("P2P_CHAT_RECEIVED".equals(evt.get("type"))) bReceivedLatch.countDown();
            });
            chatA.setUiEventNotifier(evt -> {
                if ("P2P_CHAT_ACK".equals(evt.get("type"))) aAckLatch.countDown();
                if ("P2P_READ_RECEIPT".equals(evt.get("type"))) aReadReceiptLatch.countDown();
            });

            chatA.start();
            chatB.start();
            try {
                List<String> sentIds = new ArrayList<>();
                for (int i = 1; i <= 10; i++) {
                    String id = chatA.sendChatMessage(
                            UUID.randomUUID().toString(), 100L, 2L, "127.0.0.1", portB,
                            1, "Direct P2P #" + i, null, null, null, null,
                            System.currentTimeMillis() + i
                    );
                    sentIds.add(id);
                }

                assertTrue(bReceivedLatch.await(5, TimeUnit.SECONDS), "B phải nhận đủ 10 tin P2P trực tiếp");
                assertTrue(aAckLatch.await(5, TimeUnit.SECONDS), "A phải nhận đủ 10 khung TYPE_CHAT_ACK");

                // Cả 2 SQLite đều có đúng 10 tin (không trùng)
                assertEquals(10L, storeA.countAllMessages());
                assertEquals(10L, storeB.countAllMessages());
                assertEquals(0, storeB.countUnsyncedOutgoing(2L), "Bên nhận KHÔNG bao giờ tự upload tin của bên gửi");

                // Đồng bộ lô từ A lên Server
                int synced = syncA.flushOutgoingBatchNow();
                assertEquals(10, synced);
                assertEquals(0, storeA.countUnsyncedOutgoing(1L));
                assertEquals(10, mockServer.storedMessageCount());

                // Kiểm tra khung dấu đã đọc theo mốc TYPE_READ_RECEIPT (0x04)
                chatB.sendReadReceipt(1L, "127.0.0.1", portA, 100L, 10L, sentIds.get(9));
                assertTrue(aReadReceiptLatch.await(5, TimeUnit.SECONDS), "A phải nhận được dấu đã đọc theo mốc từ B");
            } finally {
                chatA.stop();
                chatB.stop();
                syncA.stop();
            }
        }
    }

    @Test
    void killAgentBetweenOutboxAndSyncAndTransientFaultsZeroLossZeroDuplicates() throws Exception {
        Path dbPathA = tempDir.resolve("crash-recovery-a.db");

        // Pha 1: Tắt hẳn Server & bên nhận offline -> A ghi 6 tin vào SQLite Outbox rồi BỊ KILL trước khi sync!
        mockServer.stop();
        int portA1 = findFreePort();
        int deadPortB = findFreePort();

        AgentConfig cfgA1 = buildConfig("AgentCrash1", 1L, "userA", portA1, mockServer.baseUrl());
        SqliteLocalChatStore storeA1 = new SqliteLocalChatStore(dbPathA);
        storeA1.open();
        TcpP2PChatManager chatA1 = new TcpP2PChatManager(cfgA1, new UdpDiscoveryPresenceManager(cfgA1));
        chatA1.setLocalStore(storeA1);
        chatA1.start();

        for (int i = 1; i <= 6; i++) {
            chatA1.sendChatMessage(
                    UUID.randomUUID().toString(), null, 2L, "127.0.0.1", deadPortB,
                    1, "Crash-safe msg #" + i, null, null, null, null,
                    System.currentTimeMillis() + i * 10L
            );
        }
        assertEquals(6, storeA1.countUnsyncedOutgoing(1L));

        // Mô phỏng KILL Peer Agent đột ngột giữa Outbox và Sync
        chatA1.stop();
        storeA1.close();

        // Pha 2: Khởi động lại Server + bật lỗi 503 ở lần 1, 500 ở lần 2, rồi phục hồi!
        mockServer = new MockChatSyncServer();
        mockServer.injectNextUploadStatuses(503, 500);
        mockServer.start();

        AgentConfig cfgA2 = buildConfig("AgentCrash2", 1L, "userA", findFreePort(), mockServer.baseUrl());
        try (SqliteLocalChatStore storeA2 = new SqliteLocalChatStore(dbPathA)) {
            storeA2.open();
            assertEquals(6, storeA2.countUnsyncedOutgoing(1L), "SQLite Outbox phải giữ nguyên 6 tin sau khi kill Agent");

            ServerChatSyncManager syncA2 = new ServerChatSyncManager(cfgA2, storeA2);
            try {
                // Lần 1: Server 503 Backpressure -> giữ nguyên 6 tin UNSYNCED
                assertEquals(0, syncA2.flushOutgoingBatchNow());
                assertEquals(6, storeA2.countUnsyncedOutgoing(1L));

                // Chờ qua backoff rồi gọi lại -> Server 500 (DB lỗi tạm thời) -> vẫn giữ nguyên 6 tin UNSYNCED
                Thread.sleep(2100);
                assertEquals(0, syncA2.flushOutgoingBatchNow());
                assertEquals(6, storeA2.countUnsyncedOutgoing(1L));

                // Phục hồi -> gửi thành công cả 6 tin, không mất tin nào!
                Thread.sleep(2100);
                int synced = syncA2.flushOutgoingBatchNow();
                assertEquals(6, synced);
                assertEquals(0, storeA2.countUnsyncedOutgoing(1L));
                assertEquals(6, mockServer.storedMessageCount());

                // Gửi trùng lại cùng lô (mô phỏng mất HTTP ACK phía client) -> Server idempotent -> vẫn chỉ 6 dòng!
                storeA2.loadLocalHistory(2L, null, 20).messages()
                        .forEach(m -> storeA2.markSyncState(m.clientMsgId(), "UNSYNCED"));
                int reSynced = syncA2.flushOutgoingBatchNow();
                assertEquals(6, reSynced);
                assertEquals(6, mockServer.storedMessageCount(), "Bất biến: 0 tin trùng dù gửi lại cả lô 2 lần");
            } finally {
                syncA2.stop();
            }
        }
    }

    @Test
    void offlineReceiverComesOnlineAndNewDevicePullsCompleteOrderedHistory() throws Exception {
        AgentConfig cfgA = buildConfig("AgentSender", 1L, "userA", findFreePort(), mockServer.baseUrl());
        AgentConfig cfgBNewDevice = buildConfig("AgentNewPhone", 2L, "userB", findFreePort(), mockServer.baseUrl());

        try (SqliteLocalChatStore storeA = new SqliteLocalChatStore(tempDir.resolve("sender.db"));
             SqliteLocalChatStore storeBNew = new SqliteLocalChatStore(tempDir.resolve("new-device-b.db"))) {
            storeA.open();
            storeBNew.open();

            // A gửi 8 tin khi B đang hoàn toàn offline -> đồng bộ lô lên Server
            long t0 = System.currentTimeMillis() - 10_000L;
            for (int i = 1; i <= 8; i++) {
                storeA.insertOutgoingOutbox(
                        UUID.randomUUID().toString(), 500L, 2L, 1L, 1,
                        "Offline-for-B #" + i, null, null, null, null,
                        t0 + i * 100L, "", 0
                );
            }
            ServerChatSyncManager syncA = new ServerChatSyncManager(cfgA, storeA);
            assertEquals(8, syncA.flushOutgoingBatchNow());
            syncA.stop();

            // Thiết bị mới của B (SQLite trắng tinh) bật lên và kéo bù lịch sử từ Server
            assertEquals(0L, storeBNew.countAllMessages());
            ServerChatSyncManager syncB = new ServerChatSyncManager(cfgBNewDevice, storeBNew);
            try {
                int pulled1 = syncB.pullOfflineMessagesNow();
                assertEquals(8, pulled1, "Thiết bị mới của B phải nhận đủ 8 tin");
                assertTrue(mockServer.ackCount.get() >= 1, "B phải gửi POST /api/chat/sync/ack sau khi kéo tin");

                // Kéo lại lần 2 -> không có bản ghi trùng lặp
                int pulled2 = syncB.pullOfflineMessagesNow();
                assertEquals(0, pulled2);
                assertEquals(8L, storeBNew.countAllMessages());

                LocalHistoryPage hist = storeBNew.loadLocalHistory(1L, null, 30);
                assertEquals(8, hist.messages().size());
                for (int i = 0; i < 8; i++) {
                    assertEquals("Offline-for-B #" + (i + 1), hist.messages().get(i).body());
                }
            } finally {
                syncB.stop();
            }
        }
    }

    private AgentConfig buildConfig(String name, long userId, String username, int tcpPort, String serverUrl) {
        AgentConfig cfg = new AgentConfig();
        cfg.setAgentName(name);
        cfg.setBindIp("127.0.0.1");
        cfg.setAdvertiseIp("127.0.0.1");
        cfg.setTcpChatPort(tcpPort);
        cfg.setFallbackServerUrl(serverUrl);
        cfg.setCurrentUserId(userId);
        cfg.setCurrentUsername(username);
        cfg.setCurrentJwtToken("mock-valid-jwt-for-" + userId);
        cfg.setChatSyncEnabled(true);
        cfg.setChatBatchIntervalMs(60_000L);
        cfg.setChatPullIntervalMs(60_000L);
        cfg.setP2pRetryBaseMs(500L);
        cfg.setP2pRetryMaxMs(2000L);
        return cfg;
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    /**
     * Mock Server HTTP nhẹ cài đặt đúng hợp đồng POST/GET /api/chat/sync & /api/chat/sync/ack (idempotent).
     */
    private static class MockChatSyncServer {
        private HttpServer server;
        private int port;
        private final AtomicLong seq = new AtomicLong(0);
        private final Map<String, Map<String, Object>> byClientId = new LinkedHashMap<>();
        private final Queue<Integer> injectedErrorStatuses = new ConcurrentLinkedQueue<>();
        final AtomicInteger ackCount = new AtomicInteger(0);

        void injectNextUploadStatuses(int... statuses) {
            for (int st : statuses) injectedErrorStatuses.add(st);
        }

        void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            port = server.getAddress().getPort();
            server.createContext("/api/chat/sync", this::handleSync);
            server.createContext("/api/chat/sync/ack", this::handleAck);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + port;
        }

        synchronized int storedMessageCount() {
            return byClientId.size();
        }

        private void handleSync(HttpExchange ex) throws IOException {
            if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                Integer injected = injectedErrorStatuses.poll();
                if (injected != null) {
                    if (injected == 503 || injected == 429) {
                        ex.getResponseHeaders().add("Retry-After", "1");
                    }
                    sendJson(ex, injected, Map.of("error", "INJECTED_FAULT"));
                    return;
                }
                String reqText = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> req = JsonCodec.parseObject(reqText);
                @SuppressWarnings("unchecked")
                List<Object> items = (List<Object>) req.getOrDefault("messages", Collections.emptyList());

                List<String> acceptedIds = new ArrayList<>();
                List<Map<String, Object>> acceptedItems = new ArrayList<>();
                synchronized (this) {
                    for (Object o : items) {
                        if (!(o instanceof Map<?, ?> m)) continue;
                        String cid = String.valueOf(m.get("clientMsgId"));
                        Map<String, Object> existing = byClientId.get(cid);
                        long id;
                        if (existing != null) {
                            id = ((Number) existing.get("id")).longValue();
                        } else {
                            id = seq.incrementAndGet();
                            Map<String, Object> stored = new LinkedHashMap<>();
                            stored.put("id", id);
                            stored.put("conversationId", 500L);
                            stored.put("senderId", 1L);
                            stored.put("partnerUserId", 1L);
                            stored.put("clientMsgId", cid);
                            stored.put("type", m.get("type") != null ? m.get("type") : 1);
                            stored.put("body", m.get("body") != null ? m.get("body") : "");
                            stored.put("sentAtEpochMs", m.get("sentAtEpochMs") != null ? m.get("sentAtEpochMs") : System.currentTimeMillis());
                            byClientId.put(cid, stored);
                        }
                        acceptedIds.add(cid);
                        acceptedItems.add(Map.of("clientMsgId", cid, "serverId", id, "conversationId", 500L));
                    }
                }
                sendJson(ex, 200, Map.of(
                        "acceptedClientMsgIds", acceptedIds,
                        "acceptedItems", acceptedItems,
                        "rejectedItems", Collections.emptyList()
                ));
                return;
            }

            // GET /api/chat/sync?since=...
            long since = 0L;
            String q = ex.getRequestURI().getQuery();
            if (q != null) {
                for (String part : q.split("&")) {
                    if (part.startsWith("since=")) {
                        since = Long.parseLong(part.substring(6));
                    }
                }
            }
            List<Map<String, Object>> out = new ArrayList<>();
            long nextSince = since;
            synchronized (this) {
                for (Map<String, Object> msg : byClientId.values()) {
                    long id = ((Number) msg.get("id")).longValue();
                    if (id > since) {
                        out.add(msg);
                        nextSince = Math.max(nextSince, id);
                    }
                }
            }
            sendJson(ex, 200, Map.of(
                    "messages", out,
                    "nextSinceId", nextSince,
                    "hasMore", false,
                    "expiredNotifications", Collections.emptyList()
            ));
        }

        private void handleAck(HttpExchange ex) throws IOException {
            ackCount.incrementAndGet();
            sendJson(ex, 200, Map.of("ok", true));
        }

        private void sendJson(HttpExchange ex, int status, Map<String, Object> body) throws IOException {
            byte[] bytes = JsonCodec.stringify(body).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        }

        void stop() {
            if (server != null) server.stop(0);
        }
    }
}
