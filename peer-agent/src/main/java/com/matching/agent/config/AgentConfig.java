package com.matching.agent.config;

import java.io.FileInputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.Properties;

/**
 * Cấu hình mạng LAN & Local-First Chat Sync của một Peer Agent (đọc từ agent-a.properties hoặc agent-b.properties).
 * Lưu ý bảo mật: currentJwtToken chỉ lưu trong bộ nhớ (RAM), tuyệt đối không ghi xuống log hay file cấu hình.
 */
public class AgentConfig {

    private String agentName = "PeerAgent-NodeA";
    private String bindIp = "127.0.0.1";
    private String advertiseIp = detectActiveLanIp();
    private int wsBridgePort = 9001;
    private int tcpChatPort = 9101;
    private int udpPeerPort = 9201;
    private int tcpFilePort = 9301;
    private int udpDiscoveryPort = 8888;
    private int udpHeartbeatPort = 8889;
    private String broadcastIp = "255.255.255.255";
    private String fallbackServerUrl = "http://" + advertiseIp + ":8080";

    // Cấu hình Local-First SQLite + Outbox + Batch Server Sync (mặc định có thể override qua properties)
    private boolean chatSyncEnabled = true;
    private String dataDir = "data";
    private long chatBatchIntervalMs = 3000L;
    private int chatBatchSize = 20;
    private long chatPullIntervalMs = 5000L;
    private long p2pRetryBaseMs = 1000L;
    private long p2pRetryMaxMs = 30000L;

    // Thông tin phiên người dùng hiện tại (nhận từ React qua BIND_USER hoặc CLI)
    private volatile Long currentUserId;
    private volatile String currentUsername;
    private volatile String currentJwtToken;
    private volatile String discoveredServerIp;
    private volatile int discoveredServerHttpPort = 8080;

    public static AgentConfig load(String propertiesPath, Long defaultUserId, String defaultUsername) {
        AgentConfig cfg = new AgentConfig();
        cfg.currentUserId = defaultUserId;
        cfg.currentUsername = defaultUsername;

        if (propertiesPath != null && !propertiesPath.isBlank()) {
            try (InputStream in = new FileInputStream(propertiesPath)) {
                Properties props = new Properties();
                props.load(in);

                cfg.agentName = props.getProperty("agent.name", cfg.agentName).trim();
                cfg.bindIp = props.getProperty("agent.bind.ip", cfg.bindIp).trim();
                String adv = props.getProperty("agent.advertise.ip", "").trim();
                if (!adv.isEmpty() && !"0.0.0.0".equals(adv) && !"127.0.0.1".equals(adv)) {
                    cfg.advertiseIp = adv;
                }
                cfg.wsBridgePort = Integer.parseInt(props.getProperty("agent.ws.bridge.port", "9001").trim());
                cfg.tcpChatPort = Integer.parseInt(props.getProperty("agent.tcp.chat.port", "9101").trim());
                cfg.udpPeerPort = Integer.parseInt(props.getProperty("agent.udp.peer.port", "9201").trim());
                cfg.tcpFilePort = Integer.parseInt(props.getProperty("agent.tcp.file.port", "9301").trim());
                cfg.udpDiscoveryPort = Integer.parseInt(props.getProperty("network.udp.discovery.port", "8888").trim());
                cfg.broadcastIp = props.getProperty("network.udp.broadcast.ip", "255.255.255.255").trim();
                cfg.fallbackServerUrl = props.getProperty("server.fallback.url", cfg.fallbackServerUrl).trim();

                cfg.chatSyncEnabled = Boolean.parseBoolean(props.getProperty("chat.sync.enabled", "true").trim());
                cfg.dataDir = props.getProperty("agent.data.dir", cfg.dataDir).trim();
                cfg.chatBatchIntervalMs = Long.parseLong(props.getProperty("chat.sync.interval.ms", "3000").trim());
                cfg.chatBatchSize = Integer.parseInt(props.getProperty("chat.sync.batch.size", "20").trim());
                cfg.chatPullIntervalMs = Long.parseLong(props.getProperty("chat.sync.pull.interval.ms", "5000").trim());
                cfg.p2pRetryBaseMs = Long.parseLong(props.getProperty("chat.outbox.retry.base.ms", "1000").trim());
                cfg.p2pRetryMaxMs = Long.parseLong(props.getProperty("chat.outbox.retry.max.ms", "30000").trim());
            } catch (Exception e) {
                System.out.println("[AgentConfig] Không đọc được file " + propertiesPath + ", dùng cấu hình mặc định: " + e.getMessage());
            }
        }
        return cfg;
    }

    public static String detectActiveLanIp() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getDisplayName().toLowerCase();
                if (name.contains("wsl") || name.contains("hyper-v") || name.contains("virtual")) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }

    public String getEffectiveServerBaseUrl() {
        if (discoveredServerIp != null && !discoveredServerIp.isBlank()) {
            return "http://" + discoveredServerIp + ":" + discoveredServerHttpPort;
        }
        return fallbackServerUrl;
    }

    public String getEffectiveServerIp() {
        if (discoveredServerIp != null && !discoveredServerIp.isBlank()) {
            return discoveredServerIp;
        }
        try {
            String host = fallbackServerUrl.replace("http://", "").replace("https://", "");
            int colon = host.indexOf(':');
            return colon > 0 ? host.substring(0, colon) : host;
        } catch (Exception e) {
            return advertiseIp;
        }
    }

    public String getAgentName() { return agentName; }
    public void setAgentName(String agentName) { this.agentName = agentName; }
    public String getBindIp() { return bindIp; }
    public void setBindIp(String bindIp) { this.bindIp = bindIp; }
    public String getAdvertiseIp() { return advertiseIp; }
    public void setAdvertiseIp(String advertiseIp) { this.advertiseIp = advertiseIp; }
    public int getWsBridgePort() { return wsBridgePort; }
    public void setWsBridgePort(int wsBridgePort) { this.wsBridgePort = wsBridgePort; }
    public int getTcpChatPort() { return tcpChatPort; }
    public void setTcpChatPort(int tcpChatPort) { this.tcpChatPort = tcpChatPort; }
    public int getUdpPeerPort() { return udpPeerPort; }
    public void setUdpPeerPort(int udpPeerPort) { this.udpPeerPort = udpPeerPort; }
    public int getTcpFilePort() { return tcpFilePort; }
    public void setTcpFilePort(int tcpFilePort) { this.tcpFilePort = tcpFilePort; }
    public int getUdpDiscoveryPort() { return udpDiscoveryPort; }
    public void setUdpDiscoveryPort(int udpDiscoveryPort) { this.udpDiscoveryPort = udpDiscoveryPort; }
    public int getUdpHeartbeatPort() { return udpHeartbeatPort; }
    public void setUdpHeartbeatPort(int udpHeartbeatPort) { this.udpHeartbeatPort = udpHeartbeatPort; }
    public String getBroadcastIp() { return broadcastIp; }
    public String getFallbackServerUrl() { return fallbackServerUrl; }
    public void setFallbackServerUrl(String fallbackServerUrl) { this.fallbackServerUrl = fallbackServerUrl; }

    public boolean isChatSyncEnabled() { return chatSyncEnabled; }
    public void setChatSyncEnabled(boolean chatSyncEnabled) { this.chatSyncEnabled = chatSyncEnabled; }
    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public long getChatBatchIntervalMs() { return chatBatchIntervalMs; }
    public void setChatBatchIntervalMs(long chatBatchIntervalMs) { this.chatBatchIntervalMs = chatBatchIntervalMs; }
    public int getChatBatchSize() { return chatBatchSize; }
    public void setChatBatchSize(int chatBatchSize) { this.chatBatchSize = chatBatchSize; }
    public long getChatPullIntervalMs() { return chatPullIntervalMs; }
    public void setChatPullIntervalMs(long chatPullIntervalMs) { this.chatPullIntervalMs = chatPullIntervalMs; }
    public long getP2pRetryBaseMs() { return p2pRetryBaseMs; }
    public void setP2pRetryBaseMs(long p2pRetryBaseMs) { this.p2pRetryBaseMs = p2pRetryBaseMs; }
    public long getP2pRetryMaxMs() { return p2pRetryMaxMs; }
    public void setP2pRetryMaxMs(long p2pRetryMaxMs) { this.p2pRetryMaxMs = p2pRetryMaxMs; }

    public Long getCurrentUserId() { return currentUserId; }
    public void setCurrentUserId(Long currentUserId) { this.currentUserId = currentUserId; }

    public String getCurrentUsername() { return currentUsername; }
    public void setCurrentUsername(String currentUsername) { this.currentUsername = currentUsername; }

    public String getCurrentJwtToken() { return currentJwtToken; }
    public void setCurrentJwtToken(String currentJwtToken) { this.currentJwtToken = currentJwtToken; }

    public String getDiscoveredServerIp() { return discoveredServerIp; }
    public void setDiscoveredServerIp(String discoveredServerIp) { this.discoveredServerIp = discoveredServerIp; }

    public int getDiscoveredServerHttpPort() { return discoveredServerHttpPort; }
    public void setDiscoveredServerHttpPort(int discoveredServerHttpPort) { this.discoveredServerHttpPort = discoveredServerHttpPort; }
}
