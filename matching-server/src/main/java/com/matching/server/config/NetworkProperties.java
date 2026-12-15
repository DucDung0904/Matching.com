package com.matching.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Cấu hình mạng Hybrid (LAN + Internet Cloud):
 * - Gộp các mẫu CORS mặc định (LAN RFC 1918 + Vercel/Pages/Koyeb) với biến môi trường APP_CORS_EXTRA_ORIGINS.
 * - Bật/tắt tầng UDP Discovery/Heartbeat (bật trên LAN, tắt trên PaaS Cloud chỉ mở cổng HTTP/WS).
 */
@Component
@ConfigurationProperties(prefix = "app.network")
public class NetworkProperties {

    private List<String> allowedOriginPatterns = new ArrayList<>(List.of(
            "http://192.168.*.*:*",
            "http://172.*.*.*:*",
            "http://10.*.*.*:*",
            "http://127.0.0.1:*",
            "http://localhost:*",
            "https://*.vercel.app",
            "https://*.pages.dev",
            "https://*.koyeb.app"
    ));

    /**
     * Danh sách origin bổ sung phân tách bằng dấu phẩy (ví dụ: https://matching.id.vn,https://demo.me)
     */
    private String extraAllowedOrigins = "";
    private boolean udpEnabled = true;
    private int udpDiscoveryPort = 8888;
    private int udpHeartbeatPort = 8889;
    private int peerTimeoutSeconds = 15;

    public List<String> resolveAllAllowedOriginPatterns() {
        Set<String> merged = new LinkedHashSet<>();
        if (allowedOriginPatterns != null) {
            for (String p : allowedOriginPatterns) {
                if (p != null && !p.isBlank()) {
                    merged.add(p.trim());
                }
            }
        }
        if (extraAllowedOrigins != null && !extraAllowedOrigins.isBlank()) {
            Arrays.stream(extraAllowedOrigins.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(merged::add);
        }
        return new ArrayList<>(merged);
    }

    public List<String> getAllowedOriginPatterns() {
        return allowedOriginPatterns;
    }

    public void setAllowedOriginPatterns(List<String> allowedOriginPatterns) {
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    public String getExtraAllowedOrigins() {
        return extraAllowedOrigins;
    }

    public void setExtraAllowedOrigins(String extraAllowedOrigins) {
        this.extraAllowedOrigins = extraAllowedOrigins;
    }

    public boolean isUdpEnabled() {
        return udpEnabled;
    }

    public void setUdpEnabled(boolean udpEnabled) {
        this.udpEnabled = udpEnabled;
    }

    public int getUdpDiscoveryPort() {
        return udpDiscoveryPort;
    }

    public void setUdpDiscoveryPort(int udpDiscoveryPort) {
        this.udpDiscoveryPort = udpDiscoveryPort;
    }

    public int getUdpHeartbeatPort() {
        return udpHeartbeatPort;
    }

    public void setUdpHeartbeatPort(int udpHeartbeatPort) {
        this.udpHeartbeatPort = udpHeartbeatPort;
    }

    public int getPeerTimeoutSeconds() {
        return peerTimeoutSeconds;
    }

    public void setPeerTimeoutSeconds(int peerTimeoutSeconds) {
        this.peerTimeoutSeconds = peerTimeoutSeconds;
    }
}
