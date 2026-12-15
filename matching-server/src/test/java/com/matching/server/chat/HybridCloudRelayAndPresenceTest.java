package com.matching.server.chat;

import com.matching.server.config.NetworkProperties;
import com.matching.server.dto.PeerNodeDto;
import com.matching.server.service.PeerRegistryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiểm thử chế độ Hybrid (LAN P2P + Cloud Internet):
 * 1. /actuator/health cho phép Koyeb/Render kiểm tra sức khỏe không cần JWT.
 * 2. CORS chấp nhận domain HTTPS Vercel (*.vercel.app) và LAN RFC 1918.
 * 3. PeerRegistryService hỗ trợ STOMP Web Presence (Cloud Relay), ưu tiên giữ cổng LAN khi có Agent,
 *    và tự đánh dấu Offline khi đóng toàn bộ phiên trình duyệt.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HybridCloudRelayAndPresenceTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private PeerRegistryService peerRegistryService;
    @Autowired private NetworkProperties networkProperties;

    @Test
    @DisplayName("1. Koyeb Health Check (/actuator/health) & CORS HTTPS Vercel hoạt động chuẩn")
    void healthEndpointAndCloudCorsWork() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(options("/api/chat/config")
                        .header("Origin", "https://matching-demo.vercel.app")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://matching-demo.vercel.app"));

        assertThat(networkProperties.resolveAllAllowedOriginPatterns())
                .contains("https://*.vercel.app", "https://*.pages.dev", "http://192.168.*.*:*");
    }

    @Test
    @DisplayName("2. Hybrid Presence: STOMP Web Online -> nâng cấp LAN Agent -> đóng tab về Offline")
    void hybridPresenceWebAndLanCoexistCleanly() {
        long testUserId = 999_001L;
        String sess1 = "ws-sess-1";
        String sess2 = "ws-sess-2";

        // 1. Mở tab trên Internet (không có Peer Agent) -> ONLINE dạng Cloud Relay (tcpChatPort=0)
        peerRegistryService.registerWebPresence(testUserId, sess1);
        PeerNodeDto cloudNode = peerRegistryService.getPeerNode(testUserId);
        assertThat(cloudNode).isNotNull();
        assertThat(cloudNode.online()).isTrue();
        assertThat(cloudNode.lanIp()).isEqualTo(PeerRegistryService.CLOUD_RELAY_IP);
        assertThat(cloudNode.tcpChatPort()).isEqualTo(0);

        // 2. Mở thêm tab thứ 2, đóng tab 1 -> vẫn phải ONLINE
        peerRegistryService.registerWebPresence(testUserId, sess2);
        peerRegistryService.unregisterWebPresence(testUserId, sess1);
        assertThat(peerRegistryService.getPeerNode(testUserId).online()).isTrue();

        // 3. Đóng nốt tab 2 -> chuyển OFFLINE ngay lập tức
        peerRegistryService.unregisterWebPresence(testUserId, sess2);
        assertThat(peerRegistryService.getPeerNode(testUserId).online()).isFalse();

        // 4. Khi có Peer Agent LAN đăng ký trước rồi mới mở tab Web -> giữ nguyên IP:Port LAN thật
        peerRegistryService.registerOrUpdatePeer(testUserId, "192.168.1.50", 9101, 9301, 9201, 9001);
        peerRegistryService.registerWebPresence(testUserId, sess1);
        PeerNodeDto lanNode = peerRegistryService.getPeerNode(testUserId);
        assertThat(lanNode.online()).isTrue();
        assertThat(lanNode.lanIp()).isEqualTo("192.168.1.50");
        assertThat(lanNode.tcpChatPort()).isEqualTo(9101);

        // Dọn sạch session test
        peerRegistryService.unregisterWebPresence(testUserId, sess1);
    }
}
