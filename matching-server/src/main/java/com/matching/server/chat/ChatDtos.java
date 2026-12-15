package com.matching.server.chat;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;

/**
 * Bộ DTO cho API Chat Local-First + Sync theo lô + Kéo tin Offline + Phân trang Keyset.
 */
public final class ChatDtos {

    private ChatDtos() {}

    public static final int MSG_TYPE_TEXT = 1;
    public static final int MSG_TYPE_IMAGE = 2;
    public static final int MSG_TYPE_FILE = 3;
    public static final int MSG_TYPE_HEART = 4;
    public static final int MSG_TYPE_SYSTEM = 5;

    public record ChatClientConfigResponse(
            boolean enabled,
            long agentBatchIntervalMs,
            int agentBatchSize,
            int maxBatchSize,
            int maxBodyLength,
            int historyDefaultLimit,
            int retentionDays,
            int offlineTtlDays
    ) {}

    public record SyncMessageItem(
            @NotBlank(message = "clientMsgId bắt buộc")
            String clientMsgId,
            @NotNull(message = "targetUserId bắt buộc")
            Long targetUserId,
            Long conversationId,
            Integer type,
            String body,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            @NotNull(message = "sentAtEpochMs bắt buộc")
            Long sentAtEpochMs
    ) {}

    public record ChatSyncUploadRequest(
            @NotEmpty(message = "Danh sách tin đồng bộ không được rỗng")
            @Valid
            List<SyncMessageItem> messages
    ) {}

    public record AcceptedMessageRef(
            String clientMsgId,
            Long serverId,
            Long conversationId
    ) {}

    public record RejectedMessageRef(
            String clientMsgId,
            String code,
            String reason
    ) {}

    public record ChatSyncUploadResponse(
            List<String> acceptedClientMsgIds,
            List<AcceptedMessageRef> acceptedItems,
            List<RejectedMessageRef> rejectedItems,
            int newlyInsertedCount,
            int duplicateIgnoredCount
    ) {}

    public record ChatMessageDto(
            Long id,
            Long conversationId,
            Long senderId,
            Long partnerUserId,
            String clientMsgId,
            int type,
            String body,
            String mediaRef,
            Long mediaSize,
            String mediaMime,
            String mediaSha256,
            long sentAtEpochMs,
            Instant createdAt
    ) {}

    public record ExpiredMessageNoticeDto(
            Long serverId,
            Long conversationId,
            Long recipientUserId,
            String clientMsgId,
            long sentAtEpochMs,
            long expiredAtEpochMs
    ) {}

    public record ChatSyncPullResponse(
            List<ChatMessageDto> messages,
            Long nextSinceId,
            boolean hasMore,
            List<ExpiredMessageNoticeDto> expiredNotifications
    ) {}

    public record SyncAckRequest(
            @NotNull(message = "conversationId bắt buộc")
            Long conversationId,
            Long deliveredMessageId,
            Long readMessageId
    ) {}

    public record SyncAckResponse(
            Long conversationId,
            long deliveredMessageId,
            long lastReadMessageId,
            int unreadCount
    ) {}

    public record ConversationSummaryDto(
            Long conversationId,
            Long partnerUserId,
            String partnerUsername,
            String partnerDisplayName,
            Integer partnerAge,
            String partnerAvatarUrl,
            Long lastMessageId,
            Long lastMessageAtEpochMs,
            long myLastReadMessageId,
            long partnerLastReadMessageId,
            long myDeliveredMessageId,
            long partnerDeliveredMessageId,
            int unreadCount
    ) {}

    public record KeysetHistoryResponse(
            Long conversationId,
            Long partnerUserId,
            List<ChatMessageDto> messages,
            Long nextBeforeId,
            boolean hasMore,
            long myLastReadMessageId,
            long partnerLastReadMessageId,
            long myDeliveredMessageId,
            long partnerDeliveredMessageId,
            int unreadCount
    ) {}

    public record MediaUploadResponse(
            String mediaRef,
            Long conversationId,
            String originalFilename,
            String mimeType,
            long sizeBytes,
            String sha256
    ) {}

    public record RetentionRunResult(
            long deletedMessages,
            long deletedMediaFiles,
            int batchesExecuted,
            String archiveFilePath,
            long durationMs
    ) {}

    public record TypingSignalRequest(
            @NotNull(message = "targetUserId bắt buộc")
            Long targetUserId,
            boolean typing,
            int charCount
    ) {}
}
