package com.matching.server.controller;

import com.matching.server.dto.ExtendedProfileDtos.*;
import com.matching.server.dto.ProfileDto;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.ProfileExtendedService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/profiles")
public class ProfileController {

    private final MatchingAppService matchingAppService;
    private final ProfileExtendedService profileExtendedService;

    public ProfileController(
            MatchingAppService matchingAppService,
            ProfileExtendedService profileExtendedService) {
        this.matchingAppService = matchingAppService;
        this.profileExtendedService = profileExtendedService;
    }

    @GetMapping("/catalog")
    public ResponseEntity<ProfileCatalogResponse> getCatalog() {
        return ResponseEntity.ok(profileExtendedService.getCatalog());
    }

    @GetMapping("/me")
    public ResponseEntity<ProfileDto> getMyProfile(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(matchingAppService.getMyProfile(userId));
    }

    @PutMapping("/me")
    public ResponseEntity<ProfileDto> updateMyProfile(
            Authentication authentication,
            @Valid @RequestBody ProfileDto.UpdateProfileRequest request) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(matchingAppService.updateMyProfile(userId, request));
    }

    @GetMapping("/me/extended")
    public ResponseEntity<ExtendedProfileDto> getMyExtendedProfile(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(profileExtendedService.getMyExtendedProfile(userId));
    }

    @PutMapping("/me/extended")
    public ResponseEntity<ExtendedProfileDto> updateMyExtendedProfile(
            Authentication authentication,
            @Valid @RequestBody UpdateExtendedProfileRequest request) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(profileExtendedService.updateMyExtendedProfile(userId, request));
    }
}
