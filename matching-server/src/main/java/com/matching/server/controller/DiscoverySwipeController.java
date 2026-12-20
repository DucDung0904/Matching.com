package com.matching.server.controller;

import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.MatchDto;
import com.matching.server.dto.ProfileDto;
import com.matching.server.dto.SwipeDtos;
import com.matching.server.entity.Gender;
import com.matching.server.service.MatchingAppService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
public class DiscoverySwipeController {

    private final MatchingAppService matchingAppService;
    private final MatchingProperties matchingProperties;
    private final Map<Long, Deque<Long>> swipeTimestampsByUser = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Deque<Long>> eldest) {
                    return size() > 2000;
                }
            }
    );

    public DiscoverySwipeController(
            MatchingAppService matchingAppService,
            MatchingProperties matchingProperties
    ) {
        this.matchingAppService = matchingAppService;
        this.matchingProperties = matchingProperties;
    }

    @GetMapping("/discovery/suggestions")
    public ResponseEntity<List<ProfileDto>> getSuggestions(
            Authentication authentication,
            @RequestParam(required = false) Integer minAge,
            @RequestParam(required = false) Integer maxAge,
            @RequestParam(required = false) Gender gender,
            @RequestParam(required = false) String interest
    ) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(matchingAppService.getSuggestions(userId, minAge, maxAge, gender, interest));
    }

    @PostMapping("/swipes")
    public ResponseEntity<SwipeDtos.SwipeResponse> swipe(
            Authentication authentication,
            @Valid @RequestBody SwipeDtos.SwipeRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        enforceSwipeRateLimit(userId);
        return ResponseEntity.ok(matchingAppService.swipe(userId, request));
    }

    private void enforceSwipeRateLimit(Long userId) {
        int maxPerMinute = Math.max(1, matchingProperties.getSwipeRateLimitPerMinute());
        long nowMs = System.currentTimeMillis();
        long cutoffMs = nowMs - 60_000L;
        Deque<Long> window = swipeTimestampsByUser.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst() < cutoffMs) {
                window.pollFirst();
            }
            if (window.size() >= maxPerMinute) {
                throw new IllegalStateException(
                        "Bạn thao tác thích/bỏ qua quá nhanh (tối đa " + maxPerMinute + " lượt/phút). Vui lòng chậm lại!");
            }
            window.addLast(nowMs);
        }
    }

    @PostMapping("/swipes/reset")
    public ResponseEntity<Map<String, String>> resetSwipes(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        matchingAppService.resetSwipesAndMatchesForDemo(userId);
        return ResponseEntity.ok(Map.of("message", "Đã làm mới các hồ sơ đã bỏ qua để bạn xem lại (giữ nguyên ghép đôi và tin nhắn)."));
    }

    @GetMapping("/matches")
    public ResponseEntity<List<MatchDto>> getMyMatches(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(matchingAppService.getMyMatches(userId));
    }

    @DeleteMapping("/matches/{matchId}")
    public ResponseEntity<Map<String, String>> unmatch(
            Authentication authentication,
            @PathVariable Long matchId
    ) {
        Long userId = (Long) authentication.getPrincipal();
        matchingAppService.unmatch(userId, matchId);
        return ResponseEntity.ok(Map.of("message", "Đã hủy ghép đôi và xóa toàn bộ lịch sử trò chuyện liên quan"));
    }

    @DeleteMapping("/users/me")
    public ResponseEntity<Map<String, String>> deleteMyAccount(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        matchingAppService.deleteAccount(userId);
        return ResponseEntity.ok(Map.of("message", "Đã xóa tài khoản và toàn bộ lịch sử trò chuyện, tệp media liên quan"));
    }
}
