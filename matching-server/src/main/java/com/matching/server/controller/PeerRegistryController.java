package com.matching.server.controller;

import com.matching.server.dto.PeerNodeDto;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import com.matching.server.service.UdpDiscoveryAndHeartbeatServer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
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

    public PeerRegistryController(
            PeerRegistryService peerRegistryService,
            ProfileExtendedService profileExtendedService,
            UdpDiscoveryAndHeartbeatServer udpServer
    ) {
        this.peerRegistryService = peerRegistryService;
        this.profileExtendedService = profileExtendedService;
        this.udpServer = udpServer;
    }

    /**
     * Peer Agent gọi REST API này (hoặc gửi UDP Heartbeat cổng 8889) để đăng ký
     * IP LAN thật và các cổng TCP Chat (9101), TCP File (9301), UDP Peer (9201).
     */
    @PostMapping("/peers/register")
    public ResponseEntity<PeerNodeDto> registerPeer(
            @Valid @RequestBody PeerNodeDto.RegisterPeerRequest req,
            HttpServletRequest servletRequest
    ) {
        String effectiveIp = (req.lanIp() == null || req.lanIp().isBlank() || "0.0.0.0".equals(req.lanIp()))
                ? servletRequest.getRemoteAddr()
                : req.lanIp();

        PeerNodeDto node = peerRegistryService.registerOrUpdatePeer(
                req.userId(),
                effectiveIp,
                req.tcpChatPort(),
                req.tcpFilePort(),
                req.udpPeerPort(),
                req.wsBridgePort() > 0 ? req.wsBridgePort() : 9001
        );
        return ResponseEntity.ok(node);
    }

    @GetMapping("/peers")
    public ResponseEntity<List<PeerNodeDto>> getAllPeers() {
        return ResponseEntity.ok(peerRegistryService.getAllPeers());
    }

    @GetMapping("/peers/{userId}")
    public ResponseEntity<PeerNodeDto> getPeer(@PathVariable Long userId) {
        PeerNodeDto node = peerRegistryService.getPeerNode(userId);
        if (node == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(node);
    }

    /**
     * Endpoint chẩn đoán Tầng Transport cho React UI hiển thị:
     * Trả về IP LAN của Server, IP LAN thật của thiết bị gọi (Laptop/Điện thoại) và Ephemeral TCP Source Port.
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
            org.springframework.security.core.Authentication authentication,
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
