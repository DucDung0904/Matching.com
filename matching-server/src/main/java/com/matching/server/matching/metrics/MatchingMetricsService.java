package com.matching.server.matching.metrics;

import com.matching.server.entity.DailyPick;
import com.matching.server.entity.MatchRecord;
import com.matching.server.entity.Swipe;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.connect.LiveConnectEngine.LiveConnectMetricsSnapshot;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.LogisticModelTrainingService;
import com.matching.server.matching.scoring.LogisticModelTrainingService.ScorerModelStatusDto;
import com.matching.server.matching.scoring.MatchingScoringManager;
import com.matching.server.repository.*;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

/**
 * Dịch vụ Bộ chỉ số tổng hợp của Module Matching (Micrometer Gauges + Bảng thống kê JSON):
 * - Gợi ý 5 người mỗi ngày: Hit@5, tỉ lệ thích 1 chiều & 2 chiều, hệ số Gini của lượt hiển thị, độ phủ danh mục.
 * - Kết nối trực tiếp: thời gian chờ p50/p95, tỉ lệ chấp nhận đề xuất, tỉ lệ hội thoại >= N tin, tỉ lệ ghost,
 *   số lần một người bị ghép đôi trùng (PHẢI = 0), độ trễ thông báo trung bình & p95.
 * - Trạng thái bộ chấm điểm: PriorWeightsScorer vs LogisticScorer (số mẫu có nhãn, Holdout ROC-AUC).
 */
@Service
public class MatchingMetricsService {

    public record DailyRecommendationMetricsDto(
            LocalDate date,
            int totalUsersInPopulation,
            int usersWithDailyPicks,
            int totalPicksAllocated,
            int explorationPicksCount,
            int totalActedPicks,
            int likePicksCount,
            int mutualMatchPicksCount,
            double hitAt5Rate,
            double oneWayLikeRateOnActed,
            double mutualLikeRateInPicks,
            double exposureGiniCoefficient,
            double catalogCoverageRate,
            int maxCandidateExposureToday,
            String activeScorerVersion
    ) {}

    public record UnifiedMatchingMetricsDto(
            DailyRecommendationMetricsDto dailyRecommendations,
            LiveConnectMetricsSnapshot liveConnect,
            ScorerModelStatusDto scorerModel
    ) {}

    private final UserRepository userRepository;
    private final DailyPickRepository dailyPickRepository;
    private final SwipeRepository swipeRepository;
    private final MatchRecordRepository matchRecordRepository;
    private final MatchingScoringManager scoringManager;
    private final LiveConnectEngine liveConnectEngine;
    private final LogisticModelTrainingService trainingService;
    private final MeterRegistry meterRegistry;

    @Autowired
    public MatchingMetricsService(
            UserRepository userRepository,
            DailyPickRepository dailyPickRepository,
            SwipeRepository swipeRepository,
            MatchRecordRepository matchRecordRepository,
            MatchingScoringManager scoringManager,
            LiveConnectEngine liveConnectEngine,
            LogisticModelTrainingService trainingService,
            @Autowired(required = false) MeterRegistry meterRegistry
    ) {
        this.userRepository = userRepository;
        this.dailyPickRepository = dailyPickRepository;
        this.swipeRepository = swipeRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.scoringManager = scoringManager;
        this.liveConnectEngine = liveConnectEngine;
        this.trainingService = trainingService;
        this.meterRegistry = meterRegistry;
    }

    @PostConstruct
    public void registerMicrometerGauges() {
        if (meterRegistry == null) return;
        Gauge.builder("matching.daily.hit_at_5", this, s -> s.computeDailyMetrics(LocalDate.now()).hitAt5Rate())
                .description("Hit@5 rate of daily 5 recommendations")
                .register(meterRegistry);
        Gauge.builder("matching.daily.mutual_like_rate", this, s -> s.computeDailyMetrics(LocalDate.now()).mutualLikeRateInPicks())
                .description("Two-way mutual like rate in daily 5 recommendations")
                .register(meterRegistry);
        Gauge.builder("matching.daily.exposure_gini", this, s -> s.computeDailyMetrics(LocalDate.now()).exposureGiniCoefficient())
                .description("Gini coefficient of candidate exposure distribution")
                .register(meterRegistry);
        Gauge.builder("matching.daily.catalog_coverage", this, s -> s.computeDailyMetrics(LocalDate.now()).catalogCoverageRate())
                .description("Catalog coverage rate of daily recommendations")
                .register(meterRegistry);

        Gauge.builder("matching.connect.wait_p50_seconds", liveConnectEngine, e -> e.getMetricsSnapshot().waitTimeP50Seconds())
                .description("p50 queue wait time in seconds")
                .register(meterRegistry);
        Gauge.builder("matching.connect.wait_p95_seconds", liveConnectEngine, e -> e.getMetricsSnapshot().waitTimeP95Seconds())
                .description("p95 queue wait time in seconds")
                .register(meterRegistry);
        Gauge.builder("matching.connect.proposal_acceptance_rate", liveConnectEngine, e -> e.getMetricsSnapshot().proposalAcceptanceRate())
                .description("Proposal acceptance rate in Live Connect")
                .register(meterRegistry);
        Gauge.builder("matching.connect.conversations_ge_n_rate", liveConnectEngine, e -> e.getMetricsSnapshot().conversationsAtLeastNRate())
                .description("Rate of connected sessions reaching >= N messages")
                .register(meterRegistry);
        Gauge.builder("matching.connect.ghost_rate", liveConnectEngine, e -> e.getMetricsSnapshot().ghostRate())
                .description("Ghost rate in Live Connect sessions")
                .register(meterRegistry);
        Gauge.builder("matching.connect.double_match_violations", liveConnectEngine, e -> e.getMetricsSnapshot().doubleMatchViolationCount())
                .description("Number of double-match invariant violations (MUST equal 0)")
                .register(meterRegistry);
        Gauge.builder("matching.connect.notification_latency_ms", liveConnectEngine, e -> e.getMetricsSnapshot().avgNotificationLatencyMs())
                .description("Average latency from eligible pair match to STOMP notification")
                .register(meterRegistry);
    }

    @Transactional(readOnly = true)
    public UnifiedMatchingMetricsDto computeUnifiedMetrics(LocalDate targetDate) {
        return new UnifiedMatchingMetricsDto(
                computeDailyMetrics(targetDate),
                liveConnectEngine.getMetricsSnapshot(),
                trainingService.getModelStatus()
        );
    }

    @Transactional(readOnly = true)
    public DailyRecommendationMetricsDto computeDailyMetrics(LocalDate targetDate) {
        LocalDate date = targetDate != null ? targetDate : LocalDate.now();
        List<Long> allUserIds = userRepository.findAll().stream()
                .map(u -> u.getId())
                .sorted()
                .toList();
        int totalPop = allUserIds.size();

        List<DailyPick> picks = dailyPickRepository.findByPickDate(date);
        Map<Long, List<DailyPick>> picksByViewer = new HashMap<>();
        Map<Long, Integer> exposureByCandidate = new HashMap<>();
        for (Long uid : allUserIds) {
            exposureByCandidate.put(uid, 0);
        }

        int explorationCount = 0;
        int actedCount = 0;
        int likeCount = 0;

        for (DailyPick dp : picks) {
            picksByViewer.computeIfAbsent(dp.getUserId(), k -> new ArrayList<>()).add(dp);
            exposureByCandidate.merge(dp.getCandidateId(), 1, Integer::sum);
            if (dp.isExplorationSlot()) explorationCount++;
            if ("LIKED".equalsIgnoreCase(dp.getStatus())) {
                actedCount++;
                likeCount++;
            } else if ("SKIPPED".equalsIgnoreCase(dp.getStatus())) {
                actedCount++;
            }
        }

        Set<String> directedLikes = new HashSet<>();
        for (Swipe s : swipeRepository.findAll()) {
            if (s.isLiked()) {
                directedLikes.add(HardFilterContext.directedPairKey(s.getSwiper().getId(), s.getTarget().getId()));
            }
        }
        Set<String> matchedPairs = new HashSet<>();
        for (MatchRecord mr : matchRecordRepository.findAll()) {
            matchedPairs.add(HardFilterContext.symmetricPairKey(mr.getUser1().getId(), mr.getUser2().getId()));
        }

        int mutualCount = 0;
        for (DailyPick dp : picks) {
            Long a = dp.getUserId();
            Long b = dp.getCandidateId();
            boolean isMutual = matchedPairs.contains(HardFilterContext.symmetricPairKey(a, b))
                    || (directedLikes.contains(HardFilterContext.directedPairKey(a, b))
                    && directedLikes.contains(HardFilterContext.directedPairKey(b, a)));
            if (isMutual) {
                mutualCount++;
            }
        }

        int viewersWithHit = 0;
        for (List<DailyPick> userPicks : picksByViewer.values()) {
            boolean hit = userPicks.stream().anyMatch(dp ->
                    "LIKED".equalsIgnoreCase(dp.getStatus())
                            || matchedPairs.contains(HardFilterContext.symmetricPairKey(dp.getUserId(), dp.getCandidateId()))
            );
            if (hit) viewersWithHit++;
        }

        int viewersCount = picksByViewer.size();
        double hitAt5 = viewersCount > 0 ? (double) viewersWithHit / viewersCount : 0.0;
        double oneWayLikeRate = actedCount > 0 ? (double) likeCount / actedCount : 0.0;
        double mutualRate = !picks.isEmpty() ? (double) mutualCount / picks.size() : 0.0;

        List<Integer> exposureVector = new ArrayList<>(exposureByCandidate.values());
        double gini = computeGiniCoefficient(exposureVector);
        double coverage = computeCatalogCoverage(exposureVector);
        int maxExp = exposureVector.stream().mapToInt(Integer::intValue).max().orElse(0);

        return new DailyRecommendationMetricsDto(
                date,
                totalPop,
                viewersCount,
                picks.size(),
                explorationCount,
                actedCount,
                likeCount,
                mutualCount,
                FeatureExtractor.round4(hitAt5),
                FeatureExtractor.round4(oneWayLikeRate),
                FeatureExtractor.round4(mutualRate),
                FeatureExtractor.round4(gini),
                FeatureExtractor.round4(coverage),
                maxExp,
                scoringManager.getAlgoVersion()
        );
    }

    public static double computeGiniCoefficient(Collection<Integer> exposures) {
        if (exposures == null || exposures.size() <= 1) return 0.0;
        int n = exposures.size();
        double[] sorted = exposures.stream()
                .mapToDouble(v -> Math.max(0, v != null ? v : 0))
                .sorted()
                .toArray();

        double total = 0.0;
        for (double x : sorted) {
            total += x;
        }
        if (total <= 1e-12) return 0.0;

        double weightedNumerator = 0.0;
        for (int i = 0; i < n; i++) {
            int rank1Based = i + 1;
            weightedNumerator += (2.0 * rank1Based - n - 1.0) * sorted[i];
        }
        return Math.max(0.0, Math.min(1.0, weightedNumerator / (n * total)));
    }

    public static double computeCatalogCoverage(Collection<Integer> exposures) {
        if (exposures == null || exposures.isEmpty()) return 0.0;
        long covered = exposures.stream().filter(v -> v != null && v > 0).count();
        return (double) covered / exposures.size();
    }
}
