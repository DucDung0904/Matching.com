package com.matching.server.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;

/**
 * Thông tin Endpoint mạng LAN của Peer Agent lưu trong Peer Registry trên Server trung tâm.
 * Dùng để sau khi Match, Peer A biết chính xác IP LAN và TCP/UDP Port của Peer B để kết nối P2P trực tiếp.
 */
public record PeerNodeDto(
    Long userId,
    String username,
    String lanIp,
    int tcpChatPort,
    int tcpFilePort,
    int udpPeerPort,
    int wsBridgePort,
    boolean online,
    LocalDateTime lastHeartbeatAt
) {
    public record RegisterPeerRequest(
        @NotNull(message = "userId không được để trống")
        Long userId,

        @NotBlank(message = "lanIp không được để trống")
        String lanIp,

        int tcpChatPort,
        int tcpFilePort,
        int udpPeerPort,
        int wsBridgePort
    ) {}
}
