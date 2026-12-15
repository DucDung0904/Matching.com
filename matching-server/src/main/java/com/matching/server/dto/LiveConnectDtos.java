package com.matching.server.dto;

import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.model.MatchReasonDto;

import java.time.LocalDateTime;
import java.util.List;

public class LiveConnectDtos {

    public record PartnerSummaryDto(
            Long userId,
            String username,
            String displayName,
            int age,
            Gender gender,
            RelationshipGoal relationshipGoal,
            String relationshipGoalLabelVi,
            String avatarUrl,
            String bio,
            List<String> sharedInterestsVi,
            PeerNodeDto peerNode
    ) {}

    public record ConnectSessionViewDto(
            Long sessionId,
            String status, // PROPOSED, CONNECTED, ENDED, CANCELLED, EXPIRED
            double compatibilityScore,
            int compatibilityPercent,
            List<MatchReasonDto> commonReasons, // Tối đa 3 điểm chung hiển thị ở pha Đề xuất
            boolean myAccepted,
            boolean partnerAccepted,
            String myEndChoice,
            String partnerEndChoice,
            String endReason,
            int remainingAcceptSeconds,
            long connectedDurationSeconds,
            boolean mutualMatchCreated,
            MatchDto createdMatch,
            PartnerSummaryDto partner
    ) {}

    public record ConnectStatusResponse(
            String userState, // IDLE, QUEUED, PROPOSED, CONNECTED, ENDED, TIMEOUT
            long accumulatedWaitSeconds,
            int maxWaitSeconds,
            double currentDynamicThreshold,
            int onlineUsersCount,
            int queuedUsersCount,
            boolean notifyWhenAvailableOptIn,
            String statusMessage,
            ConnectSessionViewDto activeSession
    ) {}

    public record ConnectQueueRequest(
            String idempotencyKey
    ) {}

    public record ConnectActionRequest(
            String choice, // CONTINUE_FRIEND, END, REPORT (dùng cho endpoint /end)
            String reason,
            Integer messagesExchanged,
            String idempotencyKey
    ) {}

    public record ConnectWebSocketEventDto(
            String eventId,
            String eventType, // PROPOSED, ACCEPTED, CANCELLED, STARTED, ENDED, QUEUE_TIMEOUT, AVAILABLE_NOTIFICATION
            LocalDateTime timestamp,
            ConnectStatusResponse statusSnapshot
    ) {}

    public record QueueStatsBroadcastDto(
            String eventId,
            int onlineUsersCount,
            int queuedUsersCount,
            LocalDateTime timestamp
    ) {}
}
