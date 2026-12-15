package com.matching.server.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * Dịch vụ UDP chạy nền bên trong Server trung tâm:
 * 1. UDP Port 8888 (SO_BROADCAST = true): Nhận gói quảng bá "DISCOVER_MATCHING_SERVER"
 *    từ các Peer Agent trong mạng LAN và trả về IP LAN thật + Port 8080 của Server.
 * 2. UDP Port 8889: Nhận gói "HEARTBEAT|userId|lanIp|tcpChatPort|tcpFilePort|udpPeerPort|wsBridgePort"
 *    từ các Peer Agent định kỳ để duy trì trạng thái ONLINE mà không tốn tài nguyên kết nối TCP.
 */
@Component
public class UdpDiscoveryAndHeartbeatServer {

    private static final Logger log = LoggerFactory.getLogger(UdpDiscoveryAndHeartbeatServer.class);

    private final PeerRegistryService peerRegistryService;
    private final boolean udpEnabled;
    private final int discoveryPort;
    private final int heartbeatPort;
    private final int httpPort;

    private volatile boolean running = true;
    private DatagramSocket discoverySocket;
    private DatagramSocket heartbeatSocket;

    public UdpDiscoveryAndHeartbeatServer(
            PeerRegistryService peerRegistryService,
            @Value("${app.network.udp-enabled:true}") boolean udpEnabled,
            @Value("${app.network.udp-discovery-port:8888}") int discoveryPort,
            @Value("${app.network.udp-heartbeat-port:8889}") int heartbeatPort,
            @Value("${server.port:8080}") int httpPort
    ) {
        this.peerRegistryService = peerRegistryService;
        this.udpEnabled = udpEnabled;
        this.discoveryPort = discoveryPort;
        this.heartbeatPort = heartbeatPort;
        this.httpPort = httpPort;
    }

    @PostConstruct
    public void startUdpListeners() {
        if (!udpEnabled) {
            log.info("[UDP-Transport] Chế độ Cloud (app.network.udp-enabled=false): tắt UDP {}/{}, dùng STOMP WebSocket Presence",
                    discoveryPort, heartbeatPort);
            return;
        }
        startDiscoveryThread();
        startHeartbeatThread();
    }

    private void startDiscoveryThread() {
        Thread thread = new Thread(() -> {
            try {
                discoverySocket = new DatagramSocket(null);
                discoverySocket.setReuseAddress(true);
                discoverySocket.setBroadcast(true);
                discoverySocket.bind(new InetSocketAddress("0.0.0.0", discoveryPort));
                log.info("[UDP-Transport] UDP Broadcast Discovery Responder đang lắng nghe tại 0.0.0.0:{}", discoveryPort);

                byte[] buf = new byte[1024];
                while (running) {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    discoverySocket.receive(packet);
                    String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                    String senderIp = packet.getAddress().getHostAddress();
                    int senderPort = packet.getPort();

                    if (msg.startsWith("DISCOVER_MATCHING_SERVER")) {
                        String serverLanIp = resolveServerLanIp();
                        String reply = String.format("MATCHING_SERVER_HERE|%s:%d|UDP_HEARTBEAT=%d",
                                serverLanIp, httpPort, heartbeatPort);
                        byte[] replyBytes = reply.getBytes(StandardCharsets.UTF_8);
                        DatagramPacket resp = new DatagramPacket(
                                replyBytes, replyBytes.length, packet.getAddress(), senderPort);
                        discoverySocket.send(resp);
                        log.info("[UDP-Discovery] Phản hồi gói tìm Server cho Peer {}:{} -> {}",
                                senderIp, senderPort, reply);
                    }
                }
            } catch (Exception e) {
                if (running) {
                    log.warn("[UDP-Discovery] Không thể mở cổng UDP {}: {}", discoveryPort, e.getMessage());
                }
            }
        }, "Server-UDP-Discovery-8888");
        thread.setDaemon(true);
        thread.start();
    }

    private void startHeartbeatThread() {
        Thread thread = new Thread(() -> {
            try {
                heartbeatSocket = new DatagramSocket(null);
                heartbeatSocket.setReuseAddress(true);
                heartbeatSocket.bind(new InetSocketAddress("0.0.0.0", heartbeatPort));
                log.info("[UDP-Transport] UDP Heartbeat Receiver đang lắng nghe tại 0.0.0.0:{}", heartbeatPort);

                byte[] buf = new byte[1024];
                while (running) {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    heartbeatSocket.receive(packet);
                    String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();

                    // Định dạng: HEARTBEAT|userId|lanIp|tcpChatPort|tcpFilePort|udpPeerPort|wsBridgePort
                    if (msg.startsWith("HEARTBEAT|")) {
                        String[] parts = msg.split("\\|");
                        if (parts.length >= 6) {
                            Long userId = Long.parseLong(parts[1]);
                            String lanIp = parts[2].isBlank() ? packet.getAddress().getHostAddress() : parts[2];
                            int tcpChatPort = Integer.parseInt(parts[3]);
                            int tcpFilePort = Integer.parseInt(parts[4]);
                            int udpPeerPort = Integer.parseInt(parts[5]);
                            int wsBridgePort = parts.length >= 7 ? Integer.parseInt(parts[6]) : 9001;

                            peerRegistryService.registerOrUpdatePeer(
                                    userId, lanIp, tcpChatPort, tcpFilePort, udpPeerPort, wsBridgePort);

                            String ack = "HEARTBEAT_ACK|" + System.currentTimeMillis();
                            byte[] ackBytes = ack.getBytes(StandardCharsets.UTF_8);
                            DatagramPacket ackPacket = new DatagramPacket(
                                    ackBytes, ackBytes.length, packet.getAddress(), packet.getPort());
                            heartbeatSocket.send(ackPacket);
                        }
                    }
                }
            } catch (Exception e) {
                if (running) {
                    log.warn("[UDP-Heartbeat] Không thể mở cổng UDP {}: {}", heartbeatPort, e.getMessage());
                }
            }
        }, "Server-UDP-Heartbeat-8889");
        thread.setDaemon(true);
        thread.start();
    }

    public String resolveServerLanIp() {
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

    @PreDestroy
    public void stopUdpListeners() {
        running = false;
        if (discoverySocket != null && !discoverySocket.isClosed()) discoverySocket.close();
        if (heartbeatSocket != null && !heartbeatSocket.isClosed()) heartbeatSocket.close();
    }
}
