package com.matching.agent;

import com.matching.agent.bridge.LocalWebSocketBridgeServer;
import com.matching.agent.chat.TcpP2PChatManager;
import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.feature.TcpFileTransferManager;
import com.matching.agent.feature.UdpRealtimeAndReliableManager;
import com.matching.agent.storage.SqliteLocalChatStore;
import com.matching.agent.sync.ServerChatSyncManager;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * PEER AGENT P2P HYBRID (JAVA 17 - UDP DISCOVERY + TCP FRAMED CHAT + SQLITE LOCAL-FIRST + BATCH SYNC)
 */
public class PeerAgentMain {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    public static class RunningAgentNode {
        public final AgentConfig config;
        public final UdpDiscoveryPresenceManager discoveryManager;
        public final TcpP2PChatManager chatManager;
        public final TcpFileTransferManager fileManager;
        public final UdpRealtimeAndReliableManager udpManager;
        public final LocalWebSocketBridgeServer wsBridgeServer;
        public final SqliteLocalChatStore localStore;
        public final ServerChatSyncManager syncManager;

        public RunningAgentNode(
                AgentConfig config,
                UdpDiscoveryPresenceManager discoveryManager,
                TcpP2PChatManager chatManager,
                TcpFileTransferManager fileManager,
                UdpRealtimeAndReliableManager udpManager,
                LocalWebSocketBridgeServer wsBridgeServer,
                SqliteLocalChatStore localStore,
                ServerChatSyncManager syncManager
        ) {
            this.config = config;
            this.discoveryManager = discoveryManager;
            this.chatManager = chatManager;
            this.fileManager = fileManager;
            this.udpManager = udpManager;
            this.wsBridgeServer = wsBridgeServer;
            this.localStore = localStore;
            this.syncManager = syncManager;
        }

        public void stop() {
            if (syncManager != null) syncManager.stop();
            wsBridgeServer.stop();
            chatManager.stop();
            fileManager.stop();
            udpManager.stop();
            discoveryManager.stop();
            if (localStore != null) localStore.close();
        }
    }

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));

        System.out.println("==========================================================================");
        System.out.println(" PEER AGENT P2P HYBRID (LOCAL-FIRST SQLITE + OUTBOX + BATCH SERVER SYNC)");
        System.out.println("==========================================================================");

        boolean dualMode = args.length == 0 || "--dual".equalsIgnoreCase(args[0]);

        if (dualMode) {
            System.out.println("[Chế độ DUAL-NODE cho 1 Laptop + 1 Điện thoại Hotspot]");
            System.out.println(" -> Khởi chạy Agent A (9001/9101/9201/9301) cho Laptop (User 1: minh_khoa)");
            System.out.println(" -> Khởi chạy Agent B (9002/9102/9202/9302) cho Điện thoại (User 2: lan_anh)");
            System.out.println("--------------------------------------------------------------------------");

            RunningAgentNode nodeA = startAgentNode("agent-a.properties", 1L, "minh_khoa");
            RunningAgentNode nodeB = startAgentNode("agent-b.properties", 2L, "lan_anh");

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                nodeA.stop();
                nodeB.stop();
            }));
        } else {
            String propFile = args[0];
            Long userId = args.length >= 2 ? Long.parseLong(args[1]) : 1L;
            String username = args.length >= 3 ? args[2] : ("user-" + userId);

            RunningAgentNode node = startAgentNode(propFile, userId, username);
            Runtime.getRuntime().addShutdownHook(new Thread(node::stop));
        }

        Thread.currentThread().join();
    }

    public static RunningAgentNode startAgentNode(String propertiesPath, Long defaultUserId, String defaultUsername) throws Exception {
        AgentConfig config = AgentConfig.load(propertiesPath, defaultUserId, defaultUsername);
        return startAgentNode(config);
    }

    public static RunningAgentNode startAgentNode(AgentConfig config) throws Exception {
        String prefix = "[" + config.getAgentName() + "] ";

        SqliteLocalChatStore localStore = null;
        ServerChatSyncManager syncManager = null;

        if (config.isChatSyncEnabled()) {
            Path dbPath = LocalWebSocketBridgeServer.resolveUserDbPath(config, config.getCurrentUserId());
            localStore = new SqliteLocalChatStore(dbPath);
            localStore.open();
            syncManager = new ServerChatSyncManager(config, localStore);
            syncManager.setEventLogger(msg -> printLog(prefix + msg));
            printLog(prefix + "[LocalStore] Đã mở kho SQLite cục bộ tại " + dbPath.toAbsolutePath());
        }

        UdpDiscoveryPresenceManager discovery = new UdpDiscoveryPresenceManager(config);
        TcpP2PChatManager chat = new TcpP2PChatManager(config, discovery);
        chat.setLocalStore(localStore);
        chat.setSyncManager(syncManager);

        TcpFileTransferManager file = new TcpFileTransferManager(config, discovery);
        UdpRealtimeAndReliableManager udp = new UdpRealtimeAndReliableManager(config, discovery);
        LocalWebSocketBridgeServer wsBridge = new LocalWebSocketBridgeServer(
                config, discovery, chat, file, udp, localStore, syncManager
        );

        discovery.setEventLogger(msg -> printLog(prefix + msg));
        chat.setEventLogger(msg -> printLog(prefix + msg));
        file.setEventLogger(msg -> printLog(prefix + msg));
        udp.setEventLogger(msg -> printLog(prefix + msg));
        wsBridge.setEventLogger(msg -> printLog(prefix + msg));

        udp.start();
        chat.start();
        file.start();
        wsBridge.start();
        discovery.start();
        if (syncManager != null) {
            syncManager.start();
        }

        return new RunningAgentNode(config, discovery, chat, file, udp, wsBridge, localStore, syncManager);
    }

    private static synchronized void printLog(String line) {
        System.out.println("[" + LocalTime.now().format(TIME_FMT) + "] " + line);
    }
}
