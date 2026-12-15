package com.matching.server.controller;

import com.matching.server.dto.LiveConnectDtos.*;
import com.matching.server.matching.connect.LiveConnectEngine;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/connect")
public class LiveConnectController {

    private final LiveConnectEngine liveConnectEngine;

    public LiveConnectController(LiveConnectEngine liveConnectEngine) {
        this.liveConnectEngine = liveConnectEngine;
    }

    @GetMapping("/status")
    public ResponseEntity<ConnectStatusResponse> getConnectStatus(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(liveConnectEngine.getCurrentStatus(userId));
    }

    @PostMapping("/queue")
    public ResponseEntity<ConnectStatusResponse> joinQueue(
            Authentication authentication,
            @RequestBody(required = false) ConnectQueueRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        String idemKey = request != null ? request.idempotencyKey() : null;
        return ResponseEntity.ok(liveConnectEngine.joinQueue(userId, idemKey));
    }

    @DeleteMapping("/queue")
    public ResponseEntity<ConnectStatusResponse> leaveQueue(Authentication authentication) {
        Long userId = (Long) authentication.getPrincipal();
        return ResponseEntity.ok(liveConnectEngine.leaveQueue(userId));
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<ConnectStatusResponse> acceptProposal(
            Authentication authentication,
            @PathVariable("id") Long sessionId,
            @RequestBody(required = false) ConnectActionRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        String idemKey = request != null ? request.idempotencyKey() : null;
        return ResponseEntity.ok(liveConnectEngine.acceptProposal(userId, sessionId, idemKey));
    }

    @PostMapping("/{id}/decline")
    public ResponseEntity<ConnectStatusResponse> declineProposal(
            Authentication authentication,
            @PathVariable("id") Long sessionId,
            @RequestBody(required = false) ConnectActionRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        String idemKey = request != null ? request.idempotencyKey() : null;
        return ResponseEntity.ok(liveConnectEngine.declineProposal(userId, sessionId, idemKey));
    }

    @PostMapping("/{id}/end")
    public ResponseEntity<ConnectStatusResponse> endSession(
            Authentication authentication,
            @PathVariable("id") Long sessionId,
            @RequestBody(required = false) ConnectActionRequest request
    ) {
        Long userId = (Long) authentication.getPrincipal();
        String choice = request != null ? request.choice() : "END";
        String reason = request != null ? request.reason() : null;
        Integer messagesExchanged = request != null ? request.messagesExchanged() : null;
        String idemKey = request != null ? request.idempotencyKey() : null;
        return ResponseEntity.ok(liveConnectEngine.endSession(userId, sessionId, choice, reason, messagesExchanged, idemKey));
    }

    @PostMapping("/notify-opt-in")
    public ResponseEntity<ConnectStatusResponse> toggleNotifyOptIn(
            Authentication authentication,
            @RequestBody Map<String, Boolean> body
    ) {
        Long userId = (Long) authentication.getPrincipal();
        boolean optIn = body != null && Boolean.TRUE.equals(body.get("optIn"));
        return ResponseEntity.ok(liveConnectEngine.toggleNotifyWhenAvailable(userId, optIn));
    }
}
