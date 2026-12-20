package com.matching.server.controller;

import com.matching.server.dto.AuthDtos;
import com.matching.server.service.MatchingAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final MatchingAppService matchingAppService;
    private final boolean authRateLimitEnabled;

    private final Map<String, Deque<Long>> loginAttemptsByIp = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> eldest) {
                    return size() > 4096;
                }
            }
    );

    private final Map<String, Deque<Long>> registerAttemptsByIp = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> eldest) {
                    return size() > 4096;
                }
            }
    );

    public AuthController(
            MatchingAppService matchingAppService,
            @Value("${app.security.auth-rate-limit-enabled:true}") boolean authRateLimitEnabled
    ) {
        this.matchingAppService = matchingAppService;
        this.authRateLimitEnabled = authRateLimitEnabled;
    }

    @PostMapping("/register")
    public ResponseEntity<AuthDtos.AuthResponse> register(
            @Valid @RequestBody AuthDtos.RegisterRequest request,
            HttpServletRequest httpRequest
    ) {
        if (authRateLimitEnabled) {
            enforceIpRateLimit(registerAttemptsByIp, resolveClientIp(httpRequest), 10, 3_600_000L,
                    "Bạn thao tác quá nhanh, vui lòng thử lại sau ít phút!");
        }
        return ResponseEntity.ok(matchingAppService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthDtos.AuthResponse> login(
            @Valid @RequestBody AuthDtos.LoginRequest request,
            HttpServletRequest httpRequest
    ) {
        if (authRateLimitEnabled) {
            enforceIpRateLimit(loginAttemptsByIp, resolveClientIp(httpRequest), 15, 60_000L,
                    "Bạn thao tác quá nhanh, vui lòng thử lại sau ít phút!");
        }
        return ResponseEntity.ok(matchingAppService.login(request));
    }

    private void enforceIpRateLimit(
            Map<String, Deque<Long>> buckets,
            String clientIp,
            int maxRequests,
            long windowMs,
            String message
    ) {
        long nowMs = System.currentTimeMillis();
        long cutoffMs = nowMs - windowMs;
        Deque<Long> queue = buckets.computeIfAbsent(clientIp, k -> new ArrayDeque<>());
        synchronized (queue) {
            while (!queue.isEmpty() && queue.peekFirst() < cutoffMs) {
                queue.pollFirst();
            }
            if (queue.size() >= maxRequests) {
                throw new IllegalStateException(message);
            }
            queue.addLast(nowMs);
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
