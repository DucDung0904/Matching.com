package com.matching.server.config;

import com.matching.server.security.JwtService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.Collections;
import java.util.Map;

/**
 * Cấu hình STOMP WebSocket Hybrid (LAN + Internet Cloud):
 * - Bật Heartbeat 15s giữ kết nối qua Reverse Proxy Cloud (Koyeb/Cloudflare).
 * - Đọc CORS AllowedOriginPatterns động từ NetworkProperties.
 * - Xác thực Bearer JWT trên khung STOMP CONNECT để hỗ trợ Presence & Typing/Relay trên Internet.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketStompConfig implements WebSocketMessageBrokerConfigurer {

    public static final String SESSION_ATTR_USER_ID = "matchingAuthUserId";

    private final NetworkProperties networkProperties;
    private final JwtService jwtService;

    public WebSocketStompConfig(NetworkProperties networkProperties, JwtService jwtService) {
        this.networkProperties = networkProperties;
        this.jwtService = jwtService;
    }

    @Bean
    public TaskScheduler stompHeartbeatTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("stomp-heartbeat-");
        scheduler.initialize();
        return scheduler;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{15000, 15000})
                .setTaskScheduler(stompHeartbeatTaskScheduler());
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] origins = networkProperties.resolveAllAllowedOriginPatterns().toArray(new String[0]);
        registry.addEndpoint("/ws-matching")
                .setAllowedOriginPatterns(origins);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
                    String authHeader = accessor.getFirstNativeHeader("Authorization");
                    if (authHeader == null || authHeader.isBlank()) {
                        authHeader = accessor.getFirstNativeHeader("authorization");
                    }
                    if (authHeader != null && authHeader.startsWith("Bearer ")) {
                        String token = authHeader.substring(7).trim();
                        try {
                            Long userId = jwtService.extractUserId(token);
                            if (userId != null && userId > 0) {
                                accessor.setUser(new UsernamePasswordAuthenticationToken(
                                        String.valueOf(userId), null, Collections.emptyList()));
                                Map<String, Object> attrs = accessor.getSessionAttributes();
                                if (attrs != null) {
                                    attrs.put(SESSION_ATTR_USER_ID, userId);
                                }
                            }
                        } catch (Exception ignored) {
                            // Không log JWT, bỏ qua nếu token hết hạn
                        }
                    }
                }
                return message;
            }
        });
    }
}
