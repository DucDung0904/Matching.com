package com.matching.agent;

import com.matching.agent.bridge.LocalWebSocketBridgeServer;
import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.feature.TcpFileTransferManager;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

class PeerAgentSecurityHardeningTest {

    @Test
    void sanitizeTransferIdAndPartPathPreventPathTraversal() {
        String sanitized = TcpFileTransferManager.sanitizeTransferId("../../etc/passwd?foo=1");
        assertFalse(sanitized.contains(".."));
        assertFalse(sanitized.contains("/"));
        assertFalse(sanitized.contains("\\"));
        assertTrue(sanitized.matches("^[a-zA-Z0-9_-]{1,80}$"));

        String tooLong = TcpFileTransferManager.sanitizeTransferId("a".repeat(150));
        assertEquals(80, tooLong.length());

        AgentConfig cfg = new AgentConfig();
        cfg.setAgentName("TestSecAgent");
        cfg.setBindIp("127.0.0.1");
        TcpFileTransferManager mgr = new TcpFileTransferManager(
                cfg,
                new UdpDiscoveryPresenceManager(cfg)
        );
        File partFile = mgr.getPartFile("../../outside_secret");
        Path incomingRoot = Paths.get("transfers", "TestSecAgent", "incoming").toAbsolutePath().normalize();
        assertTrue(partFile.toPath().toAbsolutePath().normalize().startsWith(incomingRoot),
                "File .part phải luôn nằm an toàn bên trong thư mục incoming");
    }

    @Test
    void webSocketBridgeOriginValidationBlocksExternalSitesAgainstCswsh() {
        assertTrue(LocalWebSocketBridgeServer.isAllowedOrigin(null));
        assertTrue(LocalWebSocketBridgeServer.isAllowedOrigin("http://localhost:5173"));
        assertTrue(LocalWebSocketBridgeServer.isAllowedOrigin("http://127.0.0.1:5173"));
        assertTrue(LocalWebSocketBridgeServer.isAllowedOrigin("http://192.168.1.25:5173"));
        assertTrue(LocalWebSocketBridgeServer.isAllowedOrigin("https://matching-demo.vercel.app"));

        assertFalse(LocalWebSocketBridgeServer.isAllowedOrigin("https://evil.example.com"));
        assertFalse(LocalWebSocketBridgeServer.isAllowedOrigin("http://attacker.com:8080"));
        assertFalse(LocalWebSocketBridgeServer.isAllowedOrigin("http://matching-demo.vercel.app"));
        assertFalse(LocalWebSocketBridgeServer.isAllowedOrigin("file://"));
    }
}
