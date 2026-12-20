package com.matching.server.service;

import com.matching.server.dto.PeerNodeDto;
import com.matching.server.entity.User;
import com.matching.server.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class PeerRegistryService {

    private static final Logger log = LoggerFactory.getLogger(PeerRegistryService.class);

    public static final String CLOUD_RELAY_IP = "cloud-relay";

    private final Map<Long, PeerNodeDto> registry = new ConcurrentHashMap<>();
    private final Map<Long, Set<String>> webSessionsByUser = new ConcurrentHashMap<>();
    private final Map<String, Long> userByWebSession = new ConcurrentHashMap<>();
    private final Map<Long, LocalDateTime> lastDbOnlineSyncByUser = new ConcurrentHashMap<>();
    private final UserRepository userRepository;
    private final ProfileExtendedService profileExtendedService;
    private final SimpMessagingTemplate messagingTemplate;
    private final int peerTimeoutSeconds;
    private volatile java.util.function.Consumer<Long> onPeerOfflineListener;

    public PeerRegistryService(
            UserRepository userRepository,
            ProfileExtendedService profileExtendedService,
            SimpMessagingTemplate messagingTemplate,
            @Value("${app.network.peer-timeout-seconds:15}") int peerTimeoutSeconds
    ) {
        this.userRepository = userRepository;
        this.profileExtendedService = profileExtendedService;
        this.messagingTemplate = messagingTemplate;
        this.peerTimeoutSeconds = peerTimeoutSeconds;
    }

    public void setOnPeerOfflineListener(java.util.function.Consumer<Long> listener) {
        this.onPeerOfflineListener = listener;
    }

    public PeerNodeDto registerOrUpdatePeer(
            Long userId,
            String lanIp,
            int tcpChatPort,
            int tcpFilePort,
            int udpPeerPort,
            int wsBridgePort
    ) {
        String username = userRepository.findById(userId)
                .map(User::getUsername)
                .orElse("user-" + userId);

        // Nếu một Peer Agent tại đúng (lanIp, tcpChatPort) vừa chuyển sang phục vụ userId mới,
        // đánh dấu userId cũ trên cùng cổng đó OFFLINE ngay lập tức để tránh định tuyến nhầm gói tin.
        for (Map.Entry<Long, PeerNodeDto> entry : registry.entrySet()) {
            PeerNodeDto existing = entry.getValue();
            if (!Objects.equals(existing.userId(), userId)
                    && existing.online()
                    && Objects.equals(existing.lanIp(), lanIp)
                    && existing.tcpChatPort() == tcpChatPort) {
                PeerNodeDto evicted = new PeerNodeDto(
                        existing.userId(),
                        existing.username(),
                        existing.lanIp(),
                        existing.tcpChatPort(),
                        existing.tcpFilePort(),
                        existing.udpPeerPort(),
                        existing.wsBridgePort(),
                        false,
                        existing.lastHeartbeatAt()
                );
                registry.put(entry.getKey(), evicted);
                log.info("[PeerRegistry] Peer OFFLINE (Agent {} chuyển sang userId={}): userId={} ({})",
                        lanIp + ":" + tcpChatPort, userId, existing.userId(), existing.username());
                messagingTemplate.convertAndSend("/topic/peers", evicted);
                if (onPeerOfflineListener != null) {
                    onPeerOfflineListener.accept(existing.userId());
                }
            }
        }

        PeerNodeDto previous = registry.get(userId);
        PeerNodeDto node = new PeerNodeDto(
                userId,
                username,
                lanIp,
                tcpChatPort,
                tcpFilePort,
                udpPeerPort,
                wsBridgePort,
                true,
                LocalDateTime.now()
        );
        registry.put(userId, node);

        // Nếu peer vừa chuyển sang ONLINE hoặc đổi IP:Port thì đẩy thông báo qua WebSocket
        if (previous == null || !previous.online() || !Objects.equals(previous.lanIp(), lanIp)
                || previous.tcpChatPort() != tcpChatPort || previous.udpPeerPort() != udpPeerPort) {
            log.info("[PeerRegistry] Peer ONLINE: userId={} ({}) -> LAN IP={}, TCP_CHAT={}, TCP_FILE={}, UDP_PEER={}",
                    userId, username, lanIp, tcpChatPort, tcpFilePort, udpPeerPort);
            messagingTemplate.convertAndSend("/topic/peers", node);
        }

        // Đồng bộ thời điểm online gần nhất xuống bảng user_stats (tối đa mỗi 30 giây/lần để tối ưu I/O)
        LocalDateTime lastSynced = lastDbOnlineSyncByUser.get(userId);
        if (lastSynced == null || Duration.between(lastSynced, LocalDateTime.now()).getSeconds() >= 30) {
            lastDbOnlineSyncByUser.put(userId, LocalDateTime.now());
            try {
                profileExtendedService.touchUserOnlineHeartbeat(userId);
            } catch (Exception ignored) {}
        }
        return node;
    }

    /**
     * Đăng ký hiện diện trực tuyến qua phiên STOMP WebSocket (chế độ Hybrid / Internet không có Peer Agent).
     * Nếu người dùng đang có Peer Agent LAN hoạt động (tcpChatPort > 0), giữ nguyên IP:Port LAN thật.
     */
    public void registerWebPresence(Long userId, String sessionId) {
        if (userId == null || userId <= 0 || sessionId == null || sessionId.isBlank()) {
            return;
        }
        webSessionsByUser.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(sessionId);
        userByWebSession.put(sessionId, userId);

        PeerNodeDto existing = registry.get(userId);
        if (existing == null || !existing.online()) {
            String username = userRepository.findById(userId)
                    .map(User::getUsername)
                    .orElse("user-" + userId);
            PeerNodeDto cloudNode = new PeerNodeDto(
                    userId,
                    username,
                    CLOUD_RELAY_IP,
                    0,
                    0,
                    0,
                    0,
                    true,
                    LocalDateTime.now()
            );
            registry.put(userId, cloudNode);
            log.info("[PeerRegistry] Web Presence ONLINE (STOMP Cloud Relay): userId={} ({})", userId, username);
            messagingTemplate.convertAndSend("/topic/peers", cloudNode);
        }

        LocalDateTime lastSynced = lastDbOnlineSyncByUser.get(userId);
        if (lastSynced == null || Duration.between(lastSynced, LocalDateTime.now()).getSeconds() >= 30) {
            lastDbOnlineSyncByUser.put(userId, LocalDateTime.now());
            try {
                profileExtendedService.touchUserOnlineHeartbeat(userId);
            } catch (Exception ignored) {}
        }
    }

    public void unregisterWebSessionById(String sessionId) {
        if (sessionId == null) return;
        Long userId = userByWebSession.remove(sessionId);
        if (userId != null) {
            unregisterWebPresence(userId, sessionId);
        }
    }

    public void unregisterWebPresence(Long userId, String sessionId) {
        if (userId == null || sessionId == null) return;
        userByWebSession.remove(sessionId);
        Set<String> sessions = webSessionsByUser.get(userId);
        if (sessions != null) {
            sessions.remove(sessionId);
            if (sessions.isEmpty()) {
                webSessionsByUser.remove(userId, sessions);
            }
        }

        if (hasActiveWebSession(userId)) {
            return;
        }

        PeerNodeDto existing = registry.get(userId);
        if (existing != null && existing.online() && existing.tcpChatPort() <= 0) {
            PeerNodeDto offlineNode = new PeerNodeDto(
                    existing.userId(),
                    existing.username(),
                    existing.lanIp(),
                    0,
                    0,
                    0,
                    0,
                    false,
                    LocalDateTime.now()
            );
            registry.put(userId, offlineNode);
            log.info("[PeerRegistry] Web Presence OFFLINE (STOMP Disconnect): userId={} ({})",
                    userId, existing.username());
            messagingTemplate.convertAndSend("/topic/peers", offlineNode);
            if (onPeerOfflineListener != null) {
                onPeerOfflineListener.accept(userId);
            }
        }
    }

    public boolean hasActiveWebSession(Long userId) {
        Set<String> sessions = webSessionsByUser.get(userId);
        return sessions != null && !sessions.isEmpty();
    }

    public PeerNodeDto getPeerNode(Long userId) {
        return registry.get(userId);
    }

    public void markPeerOffline(Long userId) {
        if (userId == null) return;
        Set<String> sessions = webSessionsByUser.remove(userId);
        if (sessions != null) {
            for (String sid : sessions) {
                userByWebSession.remove(sid);
            }
        }
        lastDbOnlineSyncByUser.remove(userId);
        PeerNodeDto removed = registry.remove(userId);
        if (removed != null && removed.online()) {
            PeerNodeDto offlineNode = new PeerNodeDto(
                    removed.userId(),
                    removed.username(),
                    removed.lanIp(),
                    0,
                    0,
                    0,
                    0,
                    false,
                    LocalDateTime.now()
            );
            messagingTemplate.convertAndSend("/topic/peers", offlineNode);
            if (onPeerOfflineListener != null) {
                onPeerOfflineListener.accept(userId);
            }
        }
    }

    public List<PeerNodeDto> getAllPeers() {
        return new ArrayList<>(registry.values());
    }

    /**
     * Quét định kỳ mỗi 5 giây:
     * - Nếu Peer Agent LAN mất UDP Heartbeat quá timeout:
     *   + Nếu user vẫn còn tab STOMP đang mở -> hạ cấp mượt về Cloud Relay Online (tcpChatPort=0).
     *   + Nếu không còn phiên web -> đánh dấu OFFLINE và thông báo qua STOMP.
     */
    @Scheduled(fixedRate = 5000)
    public void evictTimedOutPeers() {
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<Long, PeerNodeDto> entry : registry.entrySet()) {
            PeerNodeDto node = entry.getValue();
            if (!node.online()) continue;

            // Phiên Web Cloud thuần (tcpChatPort == 0) duy trì sống theo kết nối STOMP
            if (node.tcpChatPort() <= 0) {
                if (!hasActiveWebSession(node.userId())) {
                    PeerNodeDto offlineNode = new PeerNodeDto(
                            node.userId(), node.username(), node.lanIp(), 0, 0, 0, 0, false, node.lastHeartbeatAt()
                    );
                    registry.put(entry.getKey(), offlineNode);
                    messagingTemplate.convertAndSend("/topic/peers", offlineNode);
                    if (onPeerOfflineListener != null) {
                        onPeerOfflineListener.accept(node.userId());
                    }
                }
                continue;
            }

            if (Duration.between(node.lastHeartbeatAt(), now).getSeconds() > peerTimeoutSeconds) {
                if (hasActiveWebSession(node.userId())) {
                    PeerNodeDto fallbackCloudNode = new PeerNodeDto(
                            node.userId(), node.username(), CLOUD_RELAY_IP, 0, 0, 0, 0, true, now
                    );
                    registry.put(entry.getKey(), fallbackCloudNode);
                    log.info("[PeerRegistry] Peer LAN timeout -> chuyển sang Web Cloud Relay: userId={} ({})",
                            node.userId(), node.username());
                    messagingTemplate.convertAndSend("/topic/peers", fallbackCloudNode);
                } else {
                    PeerNodeDto offlineNode = new PeerNodeDto(
                            node.userId(),
                            node.username(),
                            node.lanIp(),
                            node.tcpChatPort(),
                            node.tcpFilePort(),
                            node.udpPeerPort(),
                            node.wsBridgePort(),
                            false,
                            node.lastHeartbeatAt()
                    );
                    registry.put(entry.getKey(), offlineNode);
                    log.info("[PeerRegistry] Peer OFFLINE (UDP Heartbeat Timeout > {}s): userId={} ({})",
                            peerTimeoutSeconds, node.userId(), node.username());
                    messagingTemplate.convertAndSend("/topic/peers", offlineNode);
                    if (onPeerOfflineListener != null) {
                        onPeerOfflineListener.accept(node.userId());
                    }
                }
            }
        }
    }
}
