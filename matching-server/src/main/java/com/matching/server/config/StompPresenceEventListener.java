package com.matching.server.config;

import com.matching.server.service.PeerRegistryService;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.Map;

/**
 * Theo dõi trạng thái Online/Offline của trình duyệt thông qua phiên STOMP WebSocket (chế độ Internet / Cloud).
 * Khi chạy LAN kèm Peer Agent, PeerRegistryService vẫn ưu tiên giữ IP:Port LAN thật của Peer Agent.
 */
@Component
public class StompPresenceEventListener {

    private final PeerRegistryService peerRegistryService;

    public StompPresenceEventListener(PeerRegistryService peerRegistryService) {
        this.peerRegistryService = peerRegistryService;
    }

    @EventListener
    public void handleStompConnected(SessionConnectedEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = accessor.getSessionId();
        Long userId = extractUserId(accessor);
        if (userId != null && sessionId != null) {
            peerRegistryService.registerWebPresence(userId, sessionId);
        }
    }

    @EventListener
    public void handleStompDisconnected(SessionDisconnectEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = accessor.getSessionId();
        Long userId = extractUserId(accessor);
        if (userId != null && sessionId != null) {
            peerRegistryService.unregisterWebPresence(userId, sessionId);
        } else if (sessionId != null) {
            peerRegistryService.unregisterWebSessionById(sessionId);
        }
    }

    private Long extractUserId(StompHeaderAccessor accessor) {
        Principal principal = accessor.getUser();
        if (principal != null && principal.getName() != null) {
            try {
                return Long.parseLong(principal.getName());
            } catch (NumberFormatException ignored) {}
        }
        Map<String, Object> attrs = accessor.getSessionAttributes();
        if (attrs != null && attrs.get(WebSocketStompConfig.SESSION_ATTR_USER_ID) instanceof Long uid) {
            return uid;
        }
        return null;
    }
}
