package com.matching.server.controller;

import com.matching.server.dto.AuthDtos;
import com.matching.server.service.MatchingAppService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final MatchingAppService matchingAppService;

    public AuthController(MatchingAppService matchingAppService) {
        this.matchingAppService = matchingAppService;
    }

    @PostMapping("/register")
    public ResponseEntity<AuthDtos.AuthResponse> register(@Valid @RequestBody AuthDtos.RegisterRequest request) {
        return ResponseEntity.ok(matchingAppService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthDtos.AuthResponse> login(@Valid @RequestBody AuthDtos.LoginRequest request) {
        return ResponseEntity.ok(matchingAppService.login(request));
    }
}
