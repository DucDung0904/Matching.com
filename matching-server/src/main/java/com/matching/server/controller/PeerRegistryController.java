package com.matching.server.controller;

import com.matching.server.config.NetworkProperties;
import com.matching.server.dto.PeerNodeDto;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import com.matching.server.service.UdpDiscoveryAndHeartbeatServer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/api")
public class PeerRegistryController {

    private final PeerRegistryService peerRegistryService;
    private final ProfileExtendedService profileExtendedService;
    private final UdpDiscoveryAndHeartbeatServer udpServer;
    private final NetworkProperties networkProperties;

    public PeerRegistryController(
            PeerRegistryService peerRegistryService,
            ProfileExtendedService profileExtendedService,
            UdpDiscoveryAndHeartbeatServer udpServer,
            NetworkProperties networkProperties
    ) {
        this.peerRegistryService = peerRegistryService;
        this.profileExtendedService = profileExtendedService;
        this.udpServer = udpServer;
        this.networkProperties = networkProperties;
    }

    /**
     * Peer Agent gọi REST API này để đăng ký IP LAN và cổng TCP/UDP.
     * Bắt buộc JWT và chỉ được đăng ký đúng cho userId của chính tài khoản đã xác thực.
     */
    @PostMapping("/peers/register")
    public ResponseEntity<PeerNodeDto> registerPeer(
            Authentication authentication,
            @Valid @RequestBody PeerNodeDto.RegisterPeerRequest req,
            HttpServletRequest servletRequest
    ) {
        Long authUserId = (Long) authentication.getPrincipal();
        if (req.userId() != null && !Objects.equals(authUserId, req.userId())) {
            throw new IllegalArgumentException("Không có quyền đăng ký Peer thay cho người dùng khác");
        }
        String effectiveIp = (req.lanIp() == null || req.lanIp().isBlank() || "0.0.0.0".equals(req.lanIp()))
                ? servletRequest.getRemoteAddr()
                : req.lanIp();

        PeerNodeDto node = peerRegistryService.registerOrUpdatePeer(
                authUserId,
                effectiveIp,
                req.tcpChatPort(),
                req.tcpFilePort(),
                req.udpPeerPort(),
                req.wsBridgePort() > 0 ? req.wsBridgePort() : 9001
        );
        return ResponseEntity.ok(node);
    }

    @GetMapping("/peers")
    public ResponseEntity<List<PeerNodeDto>> getAllPeers(Authentication authentication) {
        Long authUserId = (Long) authentication.getPrincipal();
        boolean redactForeignLanIps = !networkProperties.isUdpEnabled();
        List<PeerNodeDto> list = peerRegistryService.getAllPeers().stream()
                .map(node -> redactForeignLanIps && !Objects.equals(node.userId(), authUserId)
                        ? redactNode(node)
                        : node)
                .toList();
        return ResponseEntity.ok(list);
    }

    @GetMapping("/peers/{userId}")
    public ResponseEntity<PeerNodeDto> getPeer(Authentication authentication, @PathVariable Long userId) {
        Long authUserId = (Long) authentication.getPrincipal();
        PeerNodeDto node = peerRegistryService.getPeerNode(userId);
        if (node == null) {
            return ResponseEntity.notFound().build();
        }
        if (!networkProperties.isUdpEnabled() && !Objects.equals(node.userId(), authUserId)) {
            return ResponseEntity.ok(redactNode(node));
        }
        return ResponseEntity.ok(node);
    }

    private PeerNodeDto redactNode(PeerNodeDto node) {
        return new PeerNodeDto(
                node.userId(),
                node.username(),
                PeerRegistryService.CLOUD_RELAY_IP,
                0,
                0,
                0,
                0,
                node.online(),
                node.lastHeartbeatAt()
        );
    }

    /**
     * Endpoint chẩn đoán Tầng Transport cho React UI hiển thị (đã bảo vệ bằng JWT).
     */
    @GetMapping("/network/info")
    public ResponseEntity<Map<String, Object>> getNetworkTransportInfo(HttpServletRequest request) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("serverLanIp", udpServer.resolveServerLanIp());
        info.put("serverHttpTcpPort", request.getLocalPort());
        info.put("serverUdpDiscoveryPort", 8888);
        info.put("serverUdpHeartbeatPort", 8889);
        info.put("clientLanIp", request.getRemoteAddr());
        info.put("clientEphemeralTcpPort", request.getRemotePort());
        info.put("transportProtocol", "HTTP/1.1 over TCP");
        return ResponseEntity.ok(info);
    }

    /**
     * Ghi nhận bộ đếm phản hồi ẩn danh từ phiên tương tác P2P (không gửi nội dung tin nhắn)
     * để tính đặc trưng Khả năng phản hồi (Response Rate, w=0.05) trong user_stats.
     */
    @PostMapping("/peers/interaction")
    public ResponseEntity<Map<String, Object>> recordPeerInteraction(
            Authentication authentication,
            @RequestBody Map<String, Object> body
    ) {
        if (authentication == null || !(authentication.getPrincipal() instanceof Long authUserId)) {
            return ResponseEntity.status(401).build();
        }
        Long requestedUserId = body != null && body.get("userId") != null
                ? Long.parseLong(String.valueOf(body.get("userId")))
                : authUserId;
        if (!Objects.equals(authUserId, requestedUserId)) {
            throw new IllegalArgumentException("Không có quyền ghi nhận tương tác thay cho người dùng khác");
        }
        boolean replied = body == null || body.get("replied") == null
                || Boolean.parseBoolean(String.valueOf(body.get("replied")));
        profileExtendedService.recordSessionInteractionOutcome(authUserId, replied);
        return ResponseEntity.ok(Map.of("recorded", true));
    }
}
