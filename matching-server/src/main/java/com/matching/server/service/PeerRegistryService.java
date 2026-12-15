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

    private final Map<Long, PeerNodeDto> registry = new ConcurrentHashMap<>();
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

    public PeerNodeDto getPeerNode(Long userId) {
        return registry.get(userId);
    }

    public List<PeerNodeDto> getAllPeers() {
        return new ArrayList<>(registry.values());
    }

    /**
     * Quét định kỳ mỗi 5 giây: nếu Peer Agent không gửi gói UDP Heartbeat quá 15 giây
     * thì đánh dấu OFFLINE và thông báo cho các client qua STOMP WebSocket.
     */
    @Scheduled(fixedRate = 5000)
    public void evictTimedOutPeers() {
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<Long, PeerNodeDto> entry : registry.entrySet()) {
            PeerNodeDto node = entry.getValue();
            if (node.online() && Duration.between(node.lastHeartbeatAt(), now).getSeconds() > peerTimeoutSeconds) {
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
