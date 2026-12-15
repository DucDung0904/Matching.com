package com.matching.server.dto;

import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.model.MatchReasonDto;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public class DailyRecommendationDtos {

    public record DailyPickCardDto(
            Long pickId,
            int rankOrder,
            boolean explorationSlot,
            String status, // PENDING, VIEWED, LIKED, SKIPPED
            String skipReason,
            double compatibilityScore,
            int compatibilityPercent,
            double pAToB,
            double pBToA,
            String algoVersion,
            Map<String, Double> featureBreakdown,
            List<MatchReasonDto> reasons,
            // Thông tin hồ sơ ứng viên
            Long candidateUserId,
            String candidateUsername,
            String displayName,
            int age,
            Gender gender,
            RelationshipGoal relationshipGoal,
            String relationshipGoalLabelVi,
            String bio,
            String avatarUrl,
            List<String> sharedInterestsVi,
            List<String> allInterestsVi,
            boolean online,
            PeerNodeDto peerNode
    ) {}

    public record TodayRecommendationsResponse(
            LocalDate pickDate,
            int maxDailyPicks,
            int totalAllocatedToday,
            int viewedOrActedCount,
            int remainingPendingCount,
            LocalDateTime nextBatchAt,
            long secondsUntilNextBatch,
            String algoVersion,
            String emptyStateReason,
            List<DailyPickCardDto> picks
    ) {}

    public record RecommendationActionRequest(
            @NotBlank(message = "Hành động không được để trống (VIEW | LIKE | SKIP)")
            String action,
            Long dwellMs,
            String skipReason,
            String idempotencyKey
    ) {}

    public record RecommendationActionResponse(
            Long pickId,
            Long candidateUserId,
            String status,
            boolean matched,
            MatchDto match,
            int viewedOrActedCount,
            int totalAllocatedToday
    ) {}
}
