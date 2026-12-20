package com.matching.server.matching.daily;

import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Giao diện bộ phân bổ Gợi ý 5 người mỗi ngày (Pluggable Daily Pick Allocator - Đặc tả Mục C.3):
 * - Bản hiện tại: GreedyCappedMmrDailyPickAllocator (Tham lam theo điểm + Giới hạn xuất hiện cap + Đa dạng hóa MMR + Khe khám phá Softmax).
 * - Có thể thay thế/nâng cấp lên MinCostMaxFlowDailyPickAllocator (luồng cực đại chi phí cực tiểu trên đồ thị hai phía/chung)
 *   mà không phải thay đổi giao diện dịch vụ DailyRecommendationService.
 */
public interface DailyPickAllocator {

    record CandidateAllocation(
            UserMatchingSnapshot candidate,
            CompatibilityScoreResult scoreResult,
            double boostedScore,
            double mmrUtility,
            int rankOrder,
            boolean explorationSlot
    ) {}

    /**
     * Phân bổ công bằng theo lô cho toàn bộ quần thể (mỗi người tối đa K gợi ý, mỗi ứng viên xuất hiện tối đa cap lần/ngày).
     */
    Map<Long, List<CandidateAllocation>> allocateDailyBatch(
            Map<Long, UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Map<Long, Integer> initialExposureCounts,
            long randomSeed
    );

    /**
     * Phân bổ công bằng theo lô chỉ cho tập targetViewerIds (vẫn giữ toàn bộ population làm ứng viên).
     */
    default Map<Long, List<CandidateAllocation>> allocateDailyBatch(
            Map<Long, UserMatchingSnapshot> population,
            Set<Long> targetViewerIds,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Map<Long, Integer> initialExposureCounts,
            long randomSeed
    ) {
        return allocateDailyBatch(population, hardFilterContext, scoringContext, initialExposureCounts, randomSeed);
    }

    /**
     * Phân bổ cho 1 người dùng đơn lẻ (khi người dùng mới vừa hoàn tất hồ sơ hoặc mở ứng dụng lần đầu trong ngày),
     * vẫn tôn trọng số lần xuất hiện hiện tại của từng ứng viên trong ngày (initialExposureCounts < cap).
     */
    List<CandidateAllocation> allocateForSingleUser(
            UserMatchingSnapshot viewerA,
            Collection<UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Map<Long, Integer> currentExposureCounts,
            long randomSeed
    );

    String getStrategyName();
}
