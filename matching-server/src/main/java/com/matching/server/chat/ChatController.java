package com.matching.server.chat;

import com.matching.server.chat.ChatAuthorizationService.ConversationRow;
import com.matching.server.chat.ChatDtos.*;
import com.matching.server.chat.ChatExceptions.ChatFeatureDisabledException;
import com.matching.server.chat.ChatExceptions.ChatPayloadTooLargeException;
import com.matching.server.chat.ChatMediaService.MediaDownload;
import com.matching.server.chat.ChatRateLimiter.Bucket;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST Controller cho phân hệ Lịch sử Chat Local-First + Sync Lô + Kéo tin Offline + Keyset + Media.
 *
 * Bảo mật:
 * - Bắt buộc JWT trên toàn bộ /api/chat/** (SecurityConfig.anyRequest().authenticated()).
 * - Feature flag app.chat.sync.enabled bọc toàn bộ chức năng mới, không ảnh hưởng chat P2P cũ khi tắt.
 * - Rate limit riêng cho sync, history và media.
 * - Không log nội dung tin nhắn hoặc JWT.
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatProperties chatProperties;
    private final ChatRateLimiter rateLimiter;
    private final ChatAuthorizationService authorizationService;
    private final ChatBatchWriteService batchWriteService;
    private final ChatHistoryAndSyncService historyAndSyncService;
    private final ChatMediaService mediaService;
    private final SimpMessagingTemplate messagingTemplate;

    public ChatController(
            ChatProperties chatProperties,
            ChatRateLimiter rateLimiter,
            ChatAuthorizationService authorizationService,
            ChatBatchWriteService batchWriteService,
            ChatHistoryAndSyncService historyAndSyncService,
            ChatMediaService mediaService,
            SimpMessagingTemplate messagingTemplate
    ) {
        this.chatProperties = chatProperties;
        this.rateLimiter = rateLimiter;
        this.authorizationService = authorizationService;
        this.batchWriteService = batchWriteService;
        this.historyAndSyncService = historyAndSyncService;
        this.mediaService = mediaService;
        this.messagingTemplate = messagingTemplate;
    }

    @GetMapping("/config")
    public ResponseEntity<ChatClientConfigResponse> getConfig() {
        ChatProperties.Sync s = chatProperties.getSync();
        return ResponseEntity.ok(new ChatClientConfigResponse(
                s.isEnabled(),
                s.getAgentBatchIntervalMs(),
                s.getAgentBatchSize(),
                s.getMaxBatchSize(),
                s.getMaxBodyLength(),
                s.getHistoryDefaultLimit(),
                chatProperties.getRetention().getDays(),
                s.getOfflineTtlDays()
        ));
    }

    @GetMapping("/conversations")
    public ResponseEntity<List<ConversationSummaryDto>> listConversations(Authentication authentication) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.HISTORY);
        return ResponseEntity.ok(historyAndSyncService.listConversations(userId));
    }

    @PostMapping("/conversations/ensure")
    public ResponseEntity<ConversationSummaryDto> ensureConversation(
            Authentication authentication,
            @RequestParam Long partnerUserId
    ) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.HISTORY);
        ConversationRow row = authorizationService.ensureAuthorizedConversation(userId, partnerUserId);
        List<ConversationSummaryDto> summaries = historyAndSyncService.listConversations(userId);
        return summaries.stream()
                .filter(c -> c.conversationId().equals(row.id()))
                .findFirst()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.ok(new ConversationSummaryDto(
                        row.id(), partnerUserId, "", "", null, null,
                        row.lastMessageId(), row.lastMessageAtEpochMs(),
                        row.isUserA(userId) ? row.lastReadA() : row.lastReadB(),
                        row.isUserA(userId) ? row.lastReadB() : row.lastReadA(),
                        row.isUserA(userId) ? row.deliveredA() : row.deliveredB(),
                        row.isUserA(userId) ? row.deliveredB() : row.deliveredA(),
                        row.isUserA(userId) ? row.unreadCountA() : row.unreadCountB()
                )));
    }

    /**
     * Ghi đồng bộ tin nhắn THEO LÔ từ người gửi (idempotent theo (conversation_id, client_msg_id)).
     */
    @PostMapping("/sync")
    public ResponseEntity<ChatSyncUploadResponse> uploadBatch(
            Authentication authentication,
            HttpServletRequest httpRequest,
            @Valid @RequestBody ChatSyncUploadRequest request
    ) {
        assertSyncEnabled();
        long contentLength = httpRequest.getContentLengthLong();
        if (contentLength > chatProperties.getSync().getMaxRequestBytes()) {
            throw new ChatPayloadTooLargeException(
                    "Kích thước yêu cầu đồng bộ vượt giới hạn (" + chatProperties.getSync().getMaxRequestBytes() + " bytes)");
        }
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.SYNC);
        return ResponseEntity.ok(batchWriteService.submitSyncBatch(userId, request));
    }

    /**
     * Kéo tin nhắn offline theo mốc since (id > since) + nhận thông báo tin hết hạn TTL.
     */
    @GetMapping("/sync")
    public ResponseEntity<ChatSyncPullResponse> pullOfflineMessages(
            Authentication authentication,
            @RequestParam(required = false, defaultValue = "0") Long since,
            @RequestParam(required = false) Integer limit
    ) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.SYNC);
        return ResponseEntity.ok(historyAndSyncService.pullOfflineSync(userId, since, limit));
    }

    /**
     * Xác nhận mốc đã nhận (delivered) và/hoặc đã đọc (last_read) theo watermark.
     */
    @PostMapping("/sync/ack")
    public ResponseEntity<SyncAckResponse> ackWatermarks(
            Authentication authentication,
            @Valid @RequestBody SyncAckRequest request
    ) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.SYNC);
        return ResponseEntity.ok(historyAndSyncService.ackSyncWatermarks(userId, request));
    }

    /**
     * Đọc lịch sử hội thoại bằng PHÂN TRANG KEYSET (id < before, cấm OFFSET).
     */
    @GetMapping("/conversations/{conversationId}/messages")
    public ResponseEntity<KeysetHistoryResponse> getHistoryKeyset(
            Authentication authentication,
            @PathVariable Long conversationId,
            @RequestParam(required = false) Long before,
            @RequestParam(required = false) Integer limit
    ) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.HISTORY);
        return ResponseEntity.ok(
                historyAndSyncService.getConversationHistoryKeyset(userId, conversationId, before, limit)
        );
    }

    /**
     * Tải tệp media ra thư mục đĩa có hạn mức (không lưu nhị phân trong DB).
     */
    @PostMapping(value = "/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<MediaUploadResponse> uploadMedia(
            Authentication authentication,
            @RequestParam(required = false) Long conversationId,
            @RequestParam(required = false) Long partnerUserId,
            @RequestPart("file") MultipartFile file
    ) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.MEDIA);
        return ResponseEntity.ok(mediaService.uploadMedia(userId, partnerUserId, conversationId, file));
    }

    /**
     * Tải xuống tệp media (kiểm tra thành viên hội thoại + chặn 2 chiều).
     */
    @GetMapping("/media/{mediaRef}")
    public ResponseEntity<Resource> downloadMedia(
            Authentication authentication,
            @PathVariable String mediaRef
    ) {
        assertSyncEnabled();
        Long userId = (Long) authentication.getPrincipal();
        rateLimiter.checkAllowed(userId, Bucket.MEDIA);
        MediaDownload dl = mediaService.loadMediaForDownload(userId, mediaRef);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(dl.mimeType()))
                .contentLength(dl.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + dl.originalFilename() + "\"")
                .body(dl.resource());
    }

    /**
     * Tín hiệu "Đang nhập..." qua STOMP (chế độ Hybrid Internet khi không dùng UDP LAN 9201).
     */
    @MessageMapping("/chat/typing")
    public void handleStompTyping(TypingSignalRequest req, Principal principal) {
        if (!chatProperties.getSync().isEnabled() || principal == null || req == null || req.targetUserId() == null) {
            return;
        }
        try {
            long senderId = Long.parseLong(principal.getName());
            authorizationService.assertCanCommunicate(senderId, req.targetUserId());
            Map<String, Object> evt = new LinkedHashMap<>();
            evt.put("eventType", "CHAT_TYPING");
            evt.put("senderUserId", senderId);
            evt.put("typing", req.typing());
            evt.put("charCount", Math.max(0, req.charCount()));
            messagingTemplate.convertAndSend("/topic/chat-events/" + req.targetUserId(), evt);
        } catch (Exception ignored) {
            // Chặn lặng lẽ nếu không có quyền hoặc đã bị chặn hai chiều
        }
    }

    private void assertSyncEnabled() {
        if (!chatProperties.getSync().isEnabled()) {
            throw new ChatFeatureDisabledException();
        }
    }
}
