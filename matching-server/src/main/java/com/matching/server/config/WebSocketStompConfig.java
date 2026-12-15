package com.matching.server.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketStompConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // Broker nội bộ đẩy thông báo Match real-time (/topic/matches/{userId}) và cập nhật Peer (/topic/peers)
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Endpoint WebSocket thuần (ws://<IP_LAN>:8080/ws-matching) cho STOMP.js
        registry.addEndpoint("/ws-matching")
                .setAllowedOriginPatterns(
                    "http://192.168.*.*:*",
                    "http://172.*.*.*:*",
                    "http://10.*.*.*:*",
                    "http://127.0.0.1:*",
                    "http://localhost:*"
                );
    }
}
