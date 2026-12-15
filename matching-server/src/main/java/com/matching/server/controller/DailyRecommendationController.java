package com.matching.server.controller;

import com.matching.server.dto.DailyRecommendationDtos.*;
import com.matching.server.matching.service.DailyRecommendationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/recommendations")
public class DailyRecommendationController {

    private final DailyRecommendationService dailyRecommendationService;

    public DailyRecommendationController(DailyRecommendationService dailyRecommendationService) {
        this.dailyRecommendationService = dailyRecommendationService;
    }

    /**
     * Lấy danh sách tối đa 5 gợi ý đóng băng trong ngày hôm nay cho người dùng đang đăng nhập.
     */
    @GetMapping("/today")
    public ResponseEntity<TodayRecommendationsResponse> getTodayRecommendations(
            Authentication authentication
    ) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(dailyRecommendationService.getTodayRecommendations(userId));
    }

    /**
     * Ghi nhận hành động tương tác trên một thẻ gợi ý: VIEW | LIKE | SKIP.
     */
    @PostMapping("/{id}/action")
    public ResponseEntity<RecommendationActionResponse> recordRecommendationAction(
            Authentication authentication,
            @PathVariable("id") Long pickId,
            @Valid @RequestBody RecommendationActionRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(dailyRecommendationService.recordAction(userId, pickId, request));
    }
}
