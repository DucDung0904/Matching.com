package com.matching.server.config;

import com.matching.server.security.JwtService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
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

import java.security.Principal;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Cấu hình STOMP WebSocket Hybrid (LAN + Internet Cloud):
 * - Khóa bảo mật chặt trên CONNECT (bắt buộc JWT), SUBSCRIBE (chống nghe lén chéo userId)
 *   và SEND (chỉ cho phép /app/**, chặn client bắn thẳng vào /topic/**).
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketStompConfig implements WebSocketMessageBrokerConfigurer {

    public static final String SESSION_ATTR_USER_ID = "matchingAuthUserId";

    private static final List<String> USER_SCOPED_TOPIC_PREFIXES = List.of(
            "/topic/chat-events/",
            "/topic/matches/",
            "/topic/connect/"
    );

    private final NetworkProperties networkProperties;
    private final JwtService jwtService;

    public WebSocketStompConfig(NetworkProperties networkProperties, JwtService jwtService) {
        this.networkProperties = networkProperties;
        this.jwtService = jwtService;
    }

    @Bean("taskScheduler")
    @Primary
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("app-scheduler-");
        scheduler.initialize();
        return scheduler;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{15000, 15000})
                .setTaskScheduler(taskScheduler());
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
        registration.interceptors(createSecurityChannelInterceptor());
    }

    public ChannelInterceptor createSecurityChannelInterceptor() {
        return new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null || accessor.getCommand() == null) {
                    return message;
                }

                StompCommand command = accessor.getCommand();

                if (StompCommand.CONNECT.equals(command)) {
                    String authHeader = accessor.getFirstNativeHeader("Authorization");
                    if (authHeader == null || authHeader.isBlank()) {
                        authHeader = accessor.getFirstNativeHeader("authorization");
                    }
                    if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                        throw new MessageDeliveryException("Unauthorized: Yêu cầu Bearer JWT hợp lệ");
                    }
                    String token = authHeader.substring(7).trim();
                    Long userId;
                    try {
                        userId = jwtService.extractUserId(token);
                    } catch (Exception ex) {
                        throw new MessageDeliveryException("Unauthorized: Token STOMP không hợp lệ hoặc đã hết hạn");
                    }
                    if (userId == null || userId <= 0) {
                        throw new MessageDeliveryException("Unauthorized: Token STOMP không hợp lệ");
                    }

                    accessor.setUser(new UsernamePasswordAuthenticationToken(
                            String.valueOf(userId), null, Collections.emptyList()));
                    Map<String, Object> attrs = accessor.getSessionAttributes();
                    if (attrs != null) {
                        attrs.put(SESSION_ATTR_USER_ID, userId);
                    }
                    return message;
                }

                if (StompCommand.SUBSCRIBE.equals(command)) {
                    Principal principal = resolvePrincipal(accessor);
                    if (principal == null || principal.getName() == null || principal.getName().isBlank()) {
                        throw new MessageDeliveryException("Unauthorized: Cần xác thực trước khi SUBSCRIBE");
                    }
                    String authUid = principal.getName();
                    String dest = accessor.getDestination();
                    if (dest == null || dest.isBlank()) {
                        throw new MessageDeliveryException("Forbidden: Đích SUBSCRIBE không hợp lệ");
                    }
                    if ("/topic/peers".equals(dest) || "/topic/connect/queue-update".equals(dest)) {
                        return message;
                    }
                    for (String prefix : USER_SCOPED_TOPIC_PREFIXES) {
                        if (dest.startsWith(prefix)) {
                            String targetUid = dest.substring(prefix.length());
                            if (!authUid.equals(targetUid)) {
                                throw new MessageDeliveryException(
                                        "Forbidden: Không được phép đăng ký kênh của người dùng khác");
                            }
                            return message;
                        }
                    }
                    if (dest.startsWith("/user/")) {
                        return message;
                    }
                    throw new MessageDeliveryException("Forbidden: Kênh SUBSCRIBE không được cấp phép");
                }

                if (StompCommand.SEND.equals(command)) {
                    Principal principal = resolvePrincipal(accessor);
                    if (principal == null || principal.getName() == null || principal.getName().isBlank()) {
                        throw new MessageDeliveryException("Unauthorized: Cần xác thực trước khi SEND");
                    }
                    String dest = accessor.getDestination();
                    if (dest == null || !dest.startsWith("/app/")) {
                        throw new MessageDeliveryException("Forbidden: Client chỉ được gửi tới /app/**");
                    }
                    return message;
                }

                return message;
            }
        };
    }

    private Principal resolvePrincipal(StompHeaderAccessor accessor) {
        if (accessor.getUser() != null) {
            return accessor.getUser();
        }
        Map<String, Object> attrs = accessor.getSessionAttributes();
        if (attrs != null && attrs.get(SESSION_ATTR_USER_ID) != null) {
            String uid = String.valueOf(attrs.get(SESSION_ATTR_USER_ID));
            return new UsernamePasswordAuthenticationToken(uid, null, Collections.emptyList());
        }
        return null;
    }
}
