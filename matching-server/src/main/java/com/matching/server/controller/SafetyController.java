package com.matching.server.controller;

import com.matching.server.dto.ExtendedProfileDtos.BlockedUserDto;
import com.matching.server.dto.ExtendedProfileDtos.SafetyActionRequest;
import com.matching.server.service.ProfileExtendedService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/safety")
public class SafetyController {

    private final ProfileExtendedService profileExtendedService;

    public SafetyController(ProfileExtendedService profileExtendedService) {
        this.profileExtendedService = profileExtendedService;
    }

    @GetMapping("/blocks")
    public ResponseEntity<List<BlockedUserDto>> getMyBlockedUsers(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(profileExtendedService.getMyBlockedUsers(userId));
    }

    @PostMapping("/block")
    public ResponseEntity<Map<String, String>> blockUser(
            Authentication authentication,
            @Valid @RequestBody SafetyActionRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        profileExtendedService.blockOrReportUser(userId, request.targetUserId(), "BLOCK", request.reason());
        return ResponseEntity.ok(Map.of("message", "Đã chặn người dùng thành công"));
    }

    @PostMapping("/report")
    public ResponseEntity<Map<String, String>> reportUser(
            Authentication authentication,
            @Valid @RequestBody SafetyActionRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        profileExtendedService.blockOrReportUser(userId, request.targetUserId(), "REPORT", request.reason());
        return ResponseEntity.ok(Map.of("message", "Đã ghi nhận báo cáo và chặn tương tác hai chiều"));
    }

    @DeleteMapping("/blocks/{targetUserId}")
    public ResponseEntity<Map<String, String>> unblockUser(
            Authentication authentication,
            @PathVariable Long targetUserId
    ) {
        Long userId = (Long) authentication.getPrincipal();
        profileExtendedService.unblockUser(userId, targetUserId);
        return ResponseEntity.ok(Map.of("message", "Đã bỏ chặn người dùng"));
    }
}
