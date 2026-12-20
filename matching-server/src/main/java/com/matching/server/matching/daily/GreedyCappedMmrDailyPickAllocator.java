package com.matching.server.matching.daily;

import com.matching.server.config.MatchingProperties;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.MatchReasonDto;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.ScoringService;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Cài đặt chuẩn Bước 4 cho Tính năng 1 (5 Gợi ý mỗi ngày):
 * 1. Lọc cứng 2 chiều (HardFilterService)
 * 2. Chấm điểm S(A,B) + Điểm thưởng nhẹ cho người mới trong 3 ngày đầu (new-user-boost-days: 3, bonus: 0.08)
 * 3. Phân bổ công bằng có giới hạn xuất hiện (daily-exposure-cap: 8 lần/ngày cho mỗi ứng viên B)
 * 4. Đa dạng hóa danh sách bằng MMR (Maximal Marginal Relevance):
 *      MMR(B | A, S_A) = λ * score(A,B) - (1 - λ) * max_{B' ∈ S_A} Sim(B, B'), với λ = 0.70
 * 5. Khe khám phá (Exploration Slot):
 *      Khi số ứng viên hợp lệ >= explorationRankMin (6), dành 1 trong K vị trí lấy từ hạng 6..20
 *      bằng lấy mẫu Softmax với nhiệt độ τ = 0.15 ("ngẫu nhiên có kiểm soát").
 */
@Component
@Primary
public class GreedyCappedMmrDailyPickAllocator implements DailyPickAllocator {

    private record ScoredCandidateEntry(
            UserMatchingSnapshot candidate,
            CompatibilityScoreResult scoreResult,
            double boostedScore,
            int initialRank
    ) {}

    private final HardFilterService hardFilterService;
    private final ScoringService scoringService;
    private final FeatureExtractor featureExtractor;
    private final MatchingProperties properties;

    public GreedyCappedMmrDailyPickAllocator(
            HardFilterService hardFilterService,
            ScoringService scoringService,
            FeatureExtractor featureExtractor,
            MatchingProperties properties
    ) {
        this.hardFilterService = hardFilterService;
        this.scoringService = scoringService;
        this.featureExtractor = featureExtractor;
        this.properties = properties;
    }

    @Override
    public Map<Long, List<CandidateAllocation>> allocateDailyBatch(
            Map<Long, UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Map<Long, Integer> initialExposureCounts,
            long randomSeed
    ) {
        if (population == null || population.isEmpty()) {
            return Collections.emptyMap();
        }
        return allocateDailyBatch(
                population,
                population.keySet(),
                hardFilterContext,
                scoringContext,
                initialExposureCounts,
                randomSeed
        );
    }

    @Override
    public Map<Long, List<CandidateAllocation>> allocateDailyBatch(
            Map<Long, UserMatchingSnapshot> population,
            Set<Long> targetViewerIds,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Map<Long, Integer> initialExposureCounts,
            long randomSeed
    ) {
        if (population == null || population.isEmpty()) {
            return Collections.emptyMap();
        }
        if (targetViewerIds != null && targetViewerIds.isEmpty()) {
            return Collections.emptyMap();
        }

        int k = Math.max(1, properties.getDaily().getPicksCount());
        int cap = Math.max(1, properties.getDaily().getDailyExposureCap());
        double lambda = properties.getDaily().getMmrLambda();
        int expMinRank = Math.max(2, properties.getDaily().getExplorationRankMin());

        Map<Long, Integer> exposureByCandidate = new HashMap<>();
        if (initialExposureCounts != null) {
            exposureByCandidate.putAll(initialExposureCounts);
        }

        // Bước 1 & 2: Sinh ứng viên thỏa lọc cứng và chấm điểm S(A,B) + New-User Boost cho từng người dùng mục tiêu A
        Map<Long, List<ScoredCandidateEntry>> rankedPoolByUser = new LinkedHashMap<>();
        Map<Long, Boolean> reserveExplorationSlotByUser = new HashMap<>();

        for (UserMatchingSnapshot viewerA : population.values()) {
            if (targetViewerIds != null && !targetViewerIds.contains(viewerA.getUserId())) {
                continue;
            }
            List<ScoredCandidateEntry> ranked = buildRankedCandidatesForViewer(
                    viewerA, population.values(), hardFilterContext, scoringContext
            );
            rankedPoolByUser.put(viewerA.getUserId(), ranked);
            // Nếu người dùng A có từ 6 ứng viên hợp lệ trở lên (và K >= 2), dành 1 khe cuối cho Khám phá Softmax (hạng 6..20)
            boolean hasExplorationPool = (k >= 2) && (ranked.size() >= expMinRank);
            reserveExplorationSlotByUser.put(viewerA.getUserId(), hasExplorationPool);
        }

        // Bước 3 & 4: Phân bổ tham lam toàn cục theo điểm MMR giảm dần có tôn trọng giới hạn cap của B
        Map<Long, List<CandidateAllocation>> allocatedByUser = new LinkedHashMap<>();
        Map<Long, Set<Long>> selectedCandidateIdsByUser = new HashMap<>();
        for (Long uid : rankedPoolByUser.keySet()) {
            allocatedByUser.put(uid, new ArrayList<>());
            selectedCandidateIdsByUser.put(uid, new HashSet<>());
        }

        while (true) {
            Long bestViewerId = null;
            ScoredCandidateEntry bestEntry = null;
            double bestMmrUtility = Double.NEGATIVE_INFINITY;

            for (Map.Entry<Long, List<ScoredCandidateEntry>> userPoolEntry : rankedPoolByUser.entrySet()) {
                Long viewerId = userPoolEntry.getKey();
                List<CandidateAllocation> currentPicks = allocatedByUser.get(viewerId);
                boolean reserveExp = reserveExplorationSlotByUser.getOrDefault(viewerId, false);
                int mainSlotsTarget = reserveExp ? (k - 1) : k;

                if (currentPicks.size() >= mainSlotsTarget) {
                    continue;
                }

                Set<Long> alreadyPicked = selectedCandidateIdsByUser.get(viewerId);
                List<ScoredCandidateEntry> pool = userPoolEntry.getValue();

                // Chỉ xét các ứng viên ở nhóm chính (hoặc toàn bộ nếu không tách khe khám phá)
                int poolLimit = reserveExp ? Math.min(expMinRank - 1, pool.size()) : pool.size();
                for (int i = 0; i < poolLimit; i++) {
                    ScoredCandidateEntry entry = pool.get(i);
                    Long candId = entry.candidate().getUserId();
                    if (alreadyPicked.contains(candId)) continue;
                    if (exposureByCandidate.getOrDefault(candId, 0) >= cap) continue;

                    double mmr = computeMmrUtility(entry, currentPicks, lambda, scoringContext);
                    if (mmr > bestMmrUtility) {
                        bestMmrUtility = mmr;
                        bestViewerId = viewerId;
                        bestEntry = entry;
                    }
                }
            }

            if (bestViewerId == null || bestEntry == null) {
                break;
            }

            List<CandidateAllocation> viewerList = allocatedByUser.get(bestViewerId);
            int nextRank = viewerList.size() + 1;
            viewerList.add(new CandidateAllocation(
                    bestEntry.candidate(),
                    bestEntry.scoreResult(),
                    bestEntry.boostedScore(),
                    FeatureExtractor.round4(bestMmrUtility),
                    nextRank,
                    false
            ));
            selectedCandidateIdsByUser.get(bestViewerId).add(bestEntry.candidate().getUserId());
            exposureByCandidate.merge(bestEntry.candidate().getUserId(), 1, Integer::sum);
        }

        // Bước 5: Chọn Khe khám phá (Exploration Slot) bằng Softmax Sampling (hạng 6..20, T=0.15)
        // và điền nốt cho người dùng chưa đủ K nếu còn ứng viên dưới ngưỡng cap
        for (Map.Entry<Long, List<ScoredCandidateEntry>> userPoolEntry : rankedPoolByUser.entrySet()) {
            Long viewerId = userPoolEntry.getKey();
            List<CandidateAllocation> currentPicks = allocatedByUser.get(viewerId);
            Set<Long> alreadyPicked = selectedCandidateIdsByUser.get(viewerId);
            List<ScoredCandidateEntry> pool = userPoolEntry.getValue();
            Random userRng = new Random(randomSeed ^ (viewerId * 0x9E3779B97F4A7C15L));

            if (reserveExplorationSlotByUser.getOrDefault(viewerId, false) && currentPicks.size() < k) {
                ScoredCandidateEntry explored = sampleExplorationCandidateSoftmax(
                        pool, alreadyPicked, exposureByCandidate, cap, userRng
                );
                if (explored != null) {
                    CompatibilityScoreResult enrichedScore = appendExplorationReason(explored.scoreResult());
                    double mmr = computeMmrUtility(explored, currentPicks, lambda, scoringContext);
                    currentPicks.add(new CandidateAllocation(
                            explored.candidate(),
                            enrichedScore,
                            explored.boostedScore(),
                            FeatureExtractor.round4(mmr),
                            currentPicks.size() + 1,
                            true
                    ));
                    alreadyPicked.add(explored.candidate().getUserId());
                    exposureByCandidate.merge(explored.candidate().getUserId(), 1, Integer::sum);
                }
            }

            // Nếu sau khi chọn khe khám phá vẫn còn thiếu (< K) và còn ứng viên dưới cap thì điền tiếp bằng MMR
            while (currentPicks.size() < k) {
                ScoredCandidateEntry nextBest = null;
                double bestMmr = Double.NEGATIVE_INFINITY;
                for (ScoredCandidateEntry entry : pool) {
                    Long cid = entry.candidate().getUserId();
                    if (alreadyPicked.contains(cid)) continue;
                    if (exposureByCandidate.getOrDefault(cid, 0) >= cap) continue;
                    double mmr = computeMmrUtility(entry, currentPicks, lambda, scoringContext);
                    if (mmr > bestMmr) {
                        bestMmr = mmr;
                        nextBest = entry;
                    }
                }
                if (nextBest == null) break;
                currentPicks.add(new CandidateAllocation(
                        nextBest.candidate(),
                        nextBest.scoreResult(),
                        nextBest.boostedScore(),
                        FeatureExtractor.round4(bestMmr),
                        currentPicks.size() + 1,
                        false
                ));
                alreadyPicked.add(nextBest.candidate().getUserId());
                exposureByCandidate.merge(nextBest.candidate().getUserId(), 1, Integer::sum);
            }
        }

        return allocatedByUser;
    }

    @Override
    public List<CandidateAllocation> allocateForSingleUser(
            UserMatchingSnapshot viewerA,
            Collection<UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Map<Long, Integer> currentExposureCounts,
            long randomSeed
    ) {
        if (viewerA == null || population == null) return Collections.emptyList();

        int k = Math.max(1, properties.getDaily().getPicksCount());
        int cap = Math.max(1, properties.getDaily().getDailyExposureCap());
        double lambda = properties.getDaily().getMmrLambda();
        int expMinRank = Math.max(2, properties.getDaily().getExplorationRankMin());

        Map<Long, Integer> exposure = new HashMap<>();
        if (currentExposureCounts != null) {
            exposure.putAll(currentExposureCounts);
        }

        List<ScoredCandidateEntry> ranked = buildRankedCandidatesForViewer(
                viewerA, population, hardFilterContext, scoringContext
        );
        // Lọc trước những ứng viên chưa vượt quá dailyExposureCap
        List<ScoredCandidateEntry> capEligible = ranked.stream()
                .filter(e -> exposure.getOrDefault(e.candidate().getUserId(), 0) < cap)
                .toList();

        if (capEligible.isEmpty()) {
            return Collections.emptyList();
        }

        boolean reserveExploration = (k >= 2) && (capEligible.size() >= expMinRank);
        int mainSlotsTarget = reserveExploration ? (k - 1) : Math.min(k, capEligible.size());
        int mainPoolLimit = reserveExploration ? (expMinRank - 1) : capEligible.size();

        List<CandidateAllocation> selected = new ArrayList<>();
        Set<Long> selectedIds = new HashSet<>();

        // Chọn tuần tự bằng MMR cho các vị trí chính
        while (selected.size() < mainSlotsTarget) {
            ScoredCandidateEntry best = null;
            double bestMmr = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < mainPoolLimit; i++) {
                ScoredCandidateEntry entry = capEligible.get(i);
                Long cid = entry.candidate().getUserId();
                if (selectedIds.contains(cid)) continue;
                double mmr = computeMmrUtility(entry, selected, lambda, scoringContext);
                if (mmr > bestMmr) {
                    bestMmr = mmr;
                    best = entry;
                }
            }
            if (best == null) break;
            selected.add(new CandidateAllocation(
                    best.candidate(),
                    best.scoreResult(),
                    best.boostedScore(),
                    FeatureExtractor.round4(bestMmr),
                    selected.size() + 1,
                    false
            ));
            selectedIds.add(best.candidate().getUserId());
            exposure.merge(best.candidate().getUserId(), 1, Integer::sum);
        }

        // Chọn 1 khe khám phá từ hạng 6..20 bằng lấy mẫu Softmax (T=0.15)
        if (reserveExploration && selected.size() < k) {
            Random rng = new Random(randomSeed ^ (viewerA.getUserId() * 0x9E3779B97F4A7C15L));
            ScoredCandidateEntry explored = sampleExplorationCandidateSoftmax(
                    capEligible, selectedIds, exposure, cap, rng
            );
            if (explored != null) {
                CompatibilityScoreResult enrichedScore = appendExplorationReason(explored.scoreResult());
                double mmr = computeMmrUtility(explored, selected, lambda, scoringContext);
                selected.add(new CandidateAllocation(
                        explored.candidate(),
                        enrichedScore,
                        explored.boostedScore(),
                        FeatureExtractor.round4(mmr),
                        selected.size() + 1,
                        true
                ));
                selectedIds.add(explored.candidate().getUserId());
            }
        }

        return selected;
    }

    private List<ScoredCandidateEntry> buildRankedCandidatesForViewer(
            UserMatchingSnapshot viewerA,
            Collection<UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext
    ) {
        List<UserMatchingSnapshot> eligible = hardFilterService.filterCandidatesForDaily(
                viewerA, population, hardFilterContext
        );
        if (eligible.isEmpty()) return Collections.emptyList();

        LocalDateTime now = scoringContext.getEvaluationTime();
        int newUserDays = properties.getDaily().getNewUserBoostDays();
        double newUserBonus = properties.getDaily().getNewUserBoostBonus();

        List<ScoredCandidateEntry> temp = new ArrayList<>(eligible.size());
        for (UserMatchingSnapshot candB : eligible) {
            CompatibilityScoreResult sr = scoringService.scorePair(viewerA, candB, scoringContext);
            boolean isNewUser = candB.getUserCreatedAt() != null
                    && now != null
                    && !candB.getUserCreatedAt().isAfter(now)
                    && Duration.between(candB.getUserCreatedAt(), now).toDays() < newUserDays;
            double boosted = FeatureExtractor.clamp01(sr.scoreS() + (isNewUser ? newUserBonus : 0.0));
            temp.add(new ScoredCandidateEntry(candB, sr, boosted, 0));
        }

        temp.sort(Comparator.comparingDouble(ScoredCandidateEntry::boostedScore).reversed()
                .thenComparing((ScoredCandidateEntry e) -> e.scoreResult().scoreS(), Comparator.reverseOrder())
                .thenComparing(e -> e.candidate().getUserId()));

        List<ScoredCandidateEntry> ranked = new ArrayList<>(temp.size());
        for (int i = 0; i < temp.size(); i++) {
            ScoredCandidateEntry e = temp.get(i);
            ranked.add(new ScoredCandidateEntry(e.candidate(), e.scoreResult(), e.boostedScore(), i + 1));
        }
        return ranked;
    }

    /**
     * Hàm hữu ích MMR (Maximal Marginal Relevance - Đặc tả Mục C.4):
     *   MMR(B | A, S_A) = λ * score(A,B) - (1 - λ) * max_{B' ∈ S_A} Sim(B, B')
     * Khi S_A rỗng (vị trí đầu tiên), trả về đúng boostedScore để chọn ứng viên điểm cao nhất làm mỏ neo.
     */
    public double computeMmrUtility(
            ScoredCandidateEntry candidateEntry,
            List<CandidateAllocation> alreadySelectedForA,
            double lambda,
            ScoringContext scoringContext
    ) {
        if (alreadySelectedForA == null || alreadySelectedForA.isEmpty()) {
            return candidateEntry.boostedScore();
        }
        double maxSim = 0.0;
        for (CandidateAllocation picked : alreadySelectedForA) {
            double sim = featureExtractor.computeCandidateSimilarity(
                    candidateEntry.candidate(), picked.candidate(), scoringContext
            );
            if (sim > maxSim) {
                maxSim = sim;
            }
        }
        return (lambda * candidateEntry.boostedScore()) - ((1.0 - lambda) * maxSim);
    }

    /**
     * Lấy mẫu Softmax có kiểm soát từ cửa sổ hạng [explorationRankMin .. explorationRankMax] (mặc định 6..20)
     * với nhiệt độ τ = explorationTemperature (mặc định 0.15):
     *   P(B_i) = exp((s_i - s_max) / τ) / Σ_j exp((s_j - s_max) / τ)
     */
    private ScoredCandidateEntry sampleExplorationCandidateSoftmax(
            List<ScoredCandidateEntry> rankedPool,
            Set<Long> alreadyPickedIds,
            Map<Long, Integer> exposureByCandidate,
            int cap,
            Random rng
    ) {
        int rMin = Math.max(2, properties.getDaily().getExplorationRankMin());
        int rMax = Math.max(rMin, properties.getDaily().getExplorationRankMax());
        double temperature = Math.max(0.01, properties.getDaily().getExplorationTemperature());

        List<ScoredCandidateEntry> candidatesInWindow = new ArrayList<>();
        for (int idx = rMin - 1; idx < Math.min(rMax, rankedPool.size()); idx++) {
            ScoredCandidateEntry entry = rankedPool.get(idx);
            Long cid = entry.candidate().getUserId();
            if (alreadyPickedIds.contains(cid)) continue;
            if (exposureByCandidate.getOrDefault(cid, 0) >= cap) continue;
            candidatesInWindow.add(entry);
        }

        if (candidatesInWindow.isEmpty()) {
            return null;
        }
        if (candidatesInWindow.size() == 1) {
            return candidatesInWindow.get(0);
        }

        double maxScore = candidatesInWindow.stream()
                .mapToDouble(ScoredCandidateEntry::boostedScore)
                .max()
                .orElse(0.0);

        double[] weights = new double[candidatesInWindow.size()];
        double weightSum = 0.0;
        for (int i = 0; i < candidatesInWindow.size(); i++) {
            double w = Math.exp((candidatesInWindow.get(i).boostedScore() - maxScore) / temperature);
            weights[i] = w;
            weightSum += w;
        }

        double draw = rng.nextDouble() * weightSum;
        double cumulative = 0.0;
        for (int i = 0; i < candidatesInWindow.size(); i++) {
            cumulative += weights[i];
            if (draw <= cumulative) {
                return candidatesInWindow.get(i);
            }
        }
        return candidatesInWindow.get(candidatesInWindow.size() - 1);
    }

    private CompatibilityScoreResult appendExplorationReason(CompatibilityScoreResult original) {
        List<MatchReasonDto> updatedReasons = new ArrayList<>(original.reasonsForA());
        updatedReasons.add(0, new MatchReasonDto(
                "EXPLORATION_SLOT",
                "Khe khám phá gu mới (lấy mẫu Softmax có kiểm soát)",
                0.15
        ));
        return new CompatibilityScoreResult(
                original.userAId(),
                original.userBId(),
                original.scoreS(),
                original.pAToB(),
                original.pBToA(),
                original.featuresAToB(),
                original.featuresBToA(),
                original.effectiveWeightsAToB(),
                original.effectiveWeightsBToA(),
                original.sharedInterestCodes(),
                original.sharedInterestNamesVi(),
                updatedReasons,
                original.reasonsForB(),
                original.algoVersion()
        );
    }

    @Override
    public String getStrategyName() {
        return "GREEDY_CAP_MMR_SOFTMAX";
    }
}
