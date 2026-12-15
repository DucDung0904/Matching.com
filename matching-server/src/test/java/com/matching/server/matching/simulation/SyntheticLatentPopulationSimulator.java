package com.matching.server.matching.simulation;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.daily.DailyPickAllocator.CandidateAllocation;
import com.matching.server.matching.daily.GreedyCappedMmrDailyPickAllocator;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.metrics.MatchingMetricsService;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.LogisticScorer;
import com.matching.server.matching.scoring.LogisticScorer.HitAtKComparisonReport;
import com.matching.server.matching.scoring.LogisticScorer.LabeledImpressionSample;
import com.matching.server.matching.scoring.LogisticScorer.TrainingEvaluationReport;
import com.matching.server.matching.scoring.PriorWeightsScorer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

/**
 * MODULE MÔ PHỎNG ĐỘC LẬP (CHỈ NẰM TRONG TEST SCOPE - TUYỆT ĐỐI KHÔNG NẠP DỮ LIỆU ẢO VÀO CSDL SẢN PHẨM):
 *
 * 1. Sinh quần thể tổng hợp N người dùng có vector sở thích tiềm ẩn (Latent Factors z_u ∈ R^6)
 *    và hàm xác suất thích thực tế (Ground-Truth Oracle P*(u -> v)).
 * 2. So sánh định lượng 3 thuật toán Gợi ý 5 người/ngày trên cùng bộ lọc cứng 2 chiều:
 *    - (A) Ngẫu nhiên thuần túy (PURE_RANDOM)
 *    - (B) Chấm điểm S(A,B) thuần túy không giới hạn cap (SCORE_ONLY_UNCAPPED)
 *    - (C) Chấm điểm S(A,B) + Phân bổ công bằng (cap=8) + Đa dạng hóa MMR (λ=0.70) + Khe khám phá Softmax (FAIR_CAPPED_MMR_SOFTMAX)
 * 3. Huấn luyện LogisticScorer từ tập mẫu có nhãn và so sánh độc lập trên tập Holdout với PriorWeightsScorer
 *    theo 2 chỉ số: Holdout ROC-AUC và Holdout Hit@5.
 * 4. Xuất biểu đồ SVG trực quan vào thư mục build tạm target/simulation-charts/.
 */
public class SyntheticLatentPopulationSimulator {

    private static final String[] COMMON_INTERESTS = {
            "music", "coffee", "travel", "movie", "foodie"
    };
    private static final String[] NICHE_INTERESTS = {
            "coding", "photography", "art", "books", "cooking", "cats",
            "badminton", "guitar", "gaming", "fitness", "hiking",
            "design", "languages", "yoga", "boardgames"
    };
    private static final String[] QUESTION_CODES = {
            "q_weekend", "q_communication", "q_planning", "q_social_energy", "q_conflict"
    };

    public record SyntheticUserAgent(
            UserMatchingSnapshot snapshot,
            double[] latentVector,
            boolean popularArchetype
    ) {}

    public record AlgorithmSimulationMetrics(
            String algorithmName,
            int totalUsers,
            int totalPicksAllocated,
            double hitAt5Rate,
            double unconstrainedMutualLikeRate,
            double realizedMutualMatchRateWithAttentionCap,
            int realizedMutualMatchPairsCount,
            double exposureGiniCoefficient,
            double catalogCoverageRate,
            int maxCandidateExposure,
            double avgIntraListDiversity
    ) {}

    public record FullSimulationComparisonResult(
            AlgorithmSimulationMetrics randomBaseline,
            AlgorithmSimulationMetrics scoreOnlyUncapped,
            AlgorithmSimulationMetrics fairCappedMmrSoftmax,
            TrainingEvaluationReport logisticTrainingReport,
            HitAtKComparisonReport holdoutHitAt5Comparison,
            Path exportedSvgChartPath
    ) {}

    private final MatchingProperties properties;
    private final FeatureExtractor featureExtractor;
    private final PriorWeightsScorer priorScorer;
    private final LogisticScorer logisticScorer;
    private final HardFilterService hardFilterService;
    private final GreedyCappedMmrDailyPickAllocator fairAllocator;
    private final LocalDateTime refTime = LocalDateTime.of(2026, 11, 25, 9, 0);

    public SyntheticLatentPopulationSimulator() {
        this.properties = new MatchingProperties();
        this.properties.getDaily().setPicksCount(5);
        this.properties.getDaily().setDailyExposureCap(8);
        this.properties.getDaily().setMmrLambda(0.70);
        this.properties.getDaily().setExplorationRankMin(6);
        this.properties.getDaily().setExplorationRankMax(20);
        this.properties.getDaily().setExplorationTemperature(0.15);
        this.properties.getScoring().setLogisticMinLabeledImpressions(200);
        this.properties.getScoring().setLogisticMinAucImprovement(0.01);

        this.featureExtractor = new FeatureExtractor(properties);
        this.priorScorer = new PriorWeightsScorer(featureExtractor, properties);
        this.logisticScorer = new LogisticScorer(featureExtractor, properties);
        this.hardFilterService = new HardFilterService(properties);
        this.fairAllocator = new GreedyCappedMmrDailyPickAllocator(
                hardFilterService, priorScorer, featureExtractor, properties
        );
    }

    public FullSimulationComparisonResult runFullBenchmark(int populationSize, long seed) throws IOException {
        Random rng = new Random(seed);
        Map<Long, SyntheticUserAgent> agents = generateSyntheticPopulation(populationSize, rng);

        Map<Long, UserMatchingSnapshot> snapshots = new LinkedHashMap<>();
        for (Map.Entry<Long, SyntheticUserAgent> e : agents.entrySet()) {
            snapshots.put(e.getKey(), e.getValue().snapshot());
        }

        // Khởi tạo lịch sử đã thích 2-3 hồ sơ cùng cụm tiềm ẩn cho mỗi người để kích hoạt đặc trưng Learned Affinity
        Map<Long, List<UserMatchingSnapshot>> likedHistory = buildInitialLikedHistory(agents, rng);
        ScoringContext scoringContext = new ScoringContext(
                ScoringContext.computeIdfMap(snapshots.values()),
                likedHistory,
                refTime
        );
        HardFilterContext hardFilterContext = new HardFilterContext(
                snapshots.size(), Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), refTime
        );

        // Tiền tính ma trận quyết định thích thực tế (Ground-Truth Likes) cho mọi cặp (u -> v)
        Map<String, Boolean> groundTruthDirectedLikes = sampleGroundTruthDecisions(agents, scoringContext, new Random(seed + 77L));

        // 1. Chạy thuật toán (A): Ngẫu nhiên thuần túy (PURE_RANDOM)
        Map<Long, List<Long>> randomAlloc = runPureRandomAllocation(snapshots, hardFilterContext, new Random(seed + 101L));
        AlgorithmSimulationMetrics randomMetrics = evaluateAllocation(
                "PURE_RANDOM", randomAlloc, snapshots, scoringContext, groundTruthDirectedLikes, 5
        );

        // 2. Chạy thuật toán (B): Chấm điểm S(A,B) thuần túy không giới hạn cap & không MMR (SCORE_ONLY_UNCAPPED)
        Map<Long, List<Long>> uncappedScoreAlloc = runUncappedPureScoringAllocation(snapshots, hardFilterContext, scoringContext);
        AlgorithmSimulationMetrics scoreOnlyMetrics = evaluateAllocation(
                "SCORE_ONLY_UNCAPPED", uncappedScoreAlloc, snapshots, scoringContext, groundTruthDirectedLikes, 5
        );

        // 3. Chạy thuật toán (C): Chấm điểm S(A,B) + Phân bổ công bằng cap=8 + MMR + Softmax (FAIR_CAPPED_MMR_SOFTMAX)
        Map<Long, List<CandidateAllocation>> fairBatch = fairAllocator.allocateDailyBatch(
                snapshots, hardFilterContext, scoringContext, Map.of(), seed + 202L
        );
        Map<Long, List<Long>> fairAlloc = new LinkedHashMap<>();
        for (Map.Entry<Long, List<CandidateAllocation>> e : fairBatch.entrySet()) {
            fairAlloc.put(e.getKey(), e.getValue().stream().map(a -> a.candidate().getUserId()).toList());
        }
        AlgorithmSimulationMetrics fairMetrics = evaluateAllocation(
                "FAIR_CAPPED_MMR_SOFTMAX", fairAlloc, snapshots, scoringContext, groundTruthDirectedLikes, 5
        );

        // 4. Sinh dữ liệu lịch sử Impressions độc lập để huấn luyện & kiểm định Holdout cho LogisticScorer vs PriorWeightsScorer
        List<LabeledImpressionSample> trainSamples = new ArrayList<>();
        List<LabeledImpressionSample> holdoutSamples = new ArrayList<>();
        List<List<LabeledImpressionSample>> holdoutUserSlates = new ArrayList<>();

        generateTrainAndHoldoutImpressionSlates(
                agents, snapshots, hardFilterContext, scoringContext,
                new Random(seed + 303L), trainSamples, holdoutSamples, holdoutUserSlates
        );

        TrainingEvaluationReport trainingReport = logisticScorer.trainAndEvaluateHoldout(
                trainSamples, holdoutSamples, trainSamples.size() + holdoutSamples.size()
        );
        HitAtKComparisonReport hitAt5Report = logisticScorer.evaluateHitAtKComparison(
                holdoutUserSlates, 5, seed + 404L
        );

        Path svgPath = Path.of("target", "simulation-charts", "step6-algorithm-comparison.svg");
        exportComparisonSvgChart(svgPath, randomMetrics, scoreOnlyMetrics, fairMetrics, trainingReport, hitAt5Report);

        return new FullSimulationComparisonResult(
                randomMetrics,
                scoreOnlyMetrics,
                fairMetrics,
                trainingReport,
                hitAt5Report,
                svgPath
        );
    }

    private Map<Long, SyntheticUserAgent> generateSyntheticPopulation(int n, Random rng) {
        Map<Long, SyntheticUserAgent> map = new LinkedHashMap<>();
        RelationshipGoal[] goals = {
                RelationshipGoal.SERIOUS_DATING,
                RelationshipGoal.LONG_TERM,
                RelationshipGoal.CASUAL,
                RelationshipGoal.FRIENDSHIP
        };

        // 4 cụm phong cách sống tiềm ẩn đối lập rõ rệt (Tech/Indoor, Arts/Creative, Outdoors/Active, Social/Foodie)
        double[][] clusterCenters = {
                {0.95, 0.08, 0.92, 0.10, 0.85, 0.15},
                {0.10, 0.95, 0.15, 0.85, 0.12, 0.90},
                {0.12, 0.15, 0.88, 0.92, 0.90, 0.10},
                {0.85, 0.88, 0.10, 0.15, 0.15, 0.92}
        };

        for (long uid = 1; uid <= n; uid++) {
            boolean isFemale = (uid % 2 == 0);
            Gender gender = isFemale ? Gender.FEMALE : Gender.MALE;
            Gender prefGender = isFemale ? Gender.MALE : Gender.FEMALE;
            int age = 20 + rng.nextInt(11); // 20..30 tuổi (mọi cặp khác giới dễ dàng khớp lọc cứng độ tuổi 18..34)

            int cluster = (int) (uid % clusterCenters.length);
            // Khoảng 12% người dùng là hồ sơ "ngôi sao" (hoàn thiện 100%, online tức thì, phản hồi cao, nhiều sở thích chung)
            boolean isSuperstar = (uid % 9 == 0);

            double[] latent = new double[6];
            for (int d = 0; d < 6; d++) {
                latent[d] = FeatureExtractor.clamp01(clusterCenters[cluster][d] + (rng.nextGaussian() * 0.10));
            }

            Map<String, String> interests = new LinkedHashMap<>();
            // Sở thích phổ biến
            interests.put(COMMON_INTERESTS[rng.nextInt(COMMON_INTERESTS.length)], "Common");
            if (isSuperstar) {
                for (String c : COMMON_INTERESTS) interests.put(c, c);
            }
            // Sở thích đặc thù theo cụm tiềm ẩn (tạo tín hiệu IDF mạnh)
            int baseNiche = (cluster * 3) % NICHE_INTERESTS.length;
            interests.put(NICHE_INTERESTS[baseNiche], NICHE_INTERESTS[baseNiche]);
            interests.put(NICHE_INTERESTS[(baseNiche + 1) % NICHE_INTERESTS.length], NICHE_INTERESTS[(baseNiche + 1) % NICHE_INTERESTS.length]);
            if (rng.nextDouble() < 0.45) {
                int extra = rng.nextInt(NICHE_INTERESTS.length);
                interests.put(NICHE_INTERESTS[extra], NICHE_INTERESTS[extra]);
            }

            Map<String, QuestionAnswerValue> qa = new LinkedHashMap<>();
            for (int q = 0; q < QUESTION_CODES.length; q++) {
                int ans = Math.max(1, Math.min(5, (int) Math.round(1.0 + latent[q] * 4.0)));
                int imp = (q < 2) ? 3 : 2;
                qa.put(QUESTION_CODES[q], new QuestionAnswerValue(ans, imp));
            }

            RelationshipGoal goal = isSuperstar
                    ? RelationshipGoal.SERIOUS_DATING
                    : goals[(cluster + (rng.nextDouble() < 0.78 ? 0 : 1)) % goals.length];

            long hoursOffline = isSuperstar ? 0 : (rng.nextDouble() < 0.45 ? rng.nextInt(12) : 24 + rng.nextInt(96));
            double responseRate = isSuperstar ? 0.96 : (0.10 + 0.85 * rng.nextDouble());
            double completion = isSuperstar ? 1.00 : (0.45 + 0.55 * rng.nextDouble());

            UserMatchingSnapshot snap = new UserMatchingSnapshot(
                    uid,
                    "sim_user_" + uid,
                    "Sim User " + uid,
                    age,
                    gender,
                    "Synthetic latent test profile",
                    null,
                    prefGender,
                    18,
                    34,
                    goal,
                    interests,
                    qa,
                    refTime.minusHours(hoursOffline),
                    responseRate,
                    completion,
                    refTime.minusDays(isSuperstar ? 20 : rng.nextInt(15) + 1),
                    hoursOffline == 0
            );

            map.put(uid, new SyntheticUserAgent(snap, latent, isSuperstar));
        }
        return map;
    }

    private Map<Long, List<UserMatchingSnapshot>> buildInitialLikedHistory(
            Map<Long, SyntheticUserAgent> agents,
            Random rng
    ) {
        Map<Long, List<UserMatchingSnapshot>> history = new HashMap<>();
        List<SyntheticUserAgent> list = new ArrayList<>(agents.values());
        for (SyntheticUserAgent viewer : list) {
            List<UserMatchingSnapshot> liked = new ArrayList<>();
            for (SyntheticUserAgent cand : list) {
                if (cand.snapshot().getUserId().equals(viewer.snapshot().getUserId())) continue;
                if (cand.snapshot().getGender() != viewer.snapshot().getPreferredGender()) continue;
                double latentCos = FeatureExtractor.cosineSimilarity(viewer.latentVector(), cand.latentVector());
                if (latentCos > 0.92 && rng.nextDouble() < 0.5) {
                    liked.add(cand.snapshot());
                    if (liked.size() >= 3) break;
                }
            }
            history.put(viewer.snapshot().getUserId(), liked);
        }
        return history;
    }

    /**
     * Hàm Oracle Ground-Truth ẩn: xác suất thực tế A thích B dựa trên sự hòa hợp lối sống (bảng hỏi),
     * hoạt động trực tuyến thực tế, tỉ lệ phản hồi, sở thích hiếm và sự tương đồng vector tiềm ẩn.
     */
    private double computeTrueLikeProbability(
            SyntheticUserAgent viewerA,
            SyntheticUserAgent candidateB,
            ScoringContext scoringContext
    ) {
        FeatureExtractor.DirectionalFeatures dir = featureExtractor.extractDirectional(
                viewerA.snapshot(), candidateB.snapshot(), scoringContext
        );
        Map<String, Double> f = dir.features();
        double latentSim = FeatureExtractor.cosineSimilarity(viewerA.latentVector(), candidateB.latentVector());

        // Trong thế giới thực mô phỏng: Người dùng chọn lọc kỹ (tỉ lệ thích ngẫu nhiên ~14%-18%) và coi trọng
        // sự hòa hợp lối sống (f_questionnaire), hoạt động trực tuyến thực tế (f_activity) và tỉ lệ phản hồi (f_response)
        // mạnh hơn đáng kể so với trọng số phỏng đoán khởi đầu PriorWeightsScorer!
        double logit = -6.10
                + 0.75 * f.get(FeatureExtractor.FEAT_INTERESTS)
                + 3.40 * f.get(FeatureExtractor.FEAT_QUESTIONNAIRE)
                + 1.35 * f.get(FeatureExtractor.FEAT_RELATIONSHIP_GOAL)
                + 0.95 * f.get(FeatureExtractor.FEAT_LEARNED_AFFINITY)
                + 3.10 * f.get(FeatureExtractor.FEAT_ACTIVITY)
                + 2.85 * f.get(FeatureExtractor.FEAT_RESPONSE_RATE)
                - 0.35 * f.get(FeatureExtractor.FEAT_PROFILE_COMPLETION)
                + 0.55 * latentSim;

        return LogisticScorer.sigmoid(logit);
    }

    private Map<String, Boolean> sampleGroundTruthDecisions(
            Map<Long, SyntheticUserAgent> agents,
            ScoringContext scoringContext,
            Random rng
    ) {
        Map<String, Boolean> decisions = new HashMap<>();
        for (SyntheticUserAgent a : agents.values()) {
            for (SyntheticUserAgent b : agents.values()) {
                if (a.snapshot().getUserId().equals(b.snapshot().getUserId())) continue;
                double p = computeTrueLikeProbability(a, b, scoringContext);
                boolean liked = rng.nextDouble() < p;
                decisions.put(HardFilterContext.directedPairKey(a.snapshot().getUserId(), b.snapshot().getUserId()), liked);
            }
        }
        return decisions;
    }

    private Map<Long, List<Long>> runPureRandomAllocation(
            Map<Long, UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            Random rng
    ) {
        int k = properties.getDaily().getPicksCount();
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (UserMatchingSnapshot viewer : population.values()) {
            List<UserMatchingSnapshot> eligible = new ArrayList<>(
                    hardFilterService.filterCandidatesForDaily(viewer, population.values(), hardFilterContext)
            );
            Collections.shuffle(eligible, rng);
            result.put(
                    viewer.getUserId(),
                    eligible.subList(0, Math.min(k, eligible.size())).stream()
                            .map(UserMatchingSnapshot::getUserId)
                            .toList()
            );
        }
        return result;
    }

    private Map<Long, List<Long>> runUncappedPureScoringAllocation(
            Map<Long, UserMatchingSnapshot> population,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext
    ) {
        int k = properties.getDaily().getPicksCount();
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (UserMatchingSnapshot viewer : population.values()) {
            List<UserMatchingSnapshot> eligible = hardFilterService.filterCandidatesForDaily(
                    viewer, population.values(), hardFilterContext
            );
            List<CompatibilityScoreResult> scored = new ArrayList<>(eligible.size());
            for (UserMatchingSnapshot cand : eligible) {
                scored.add(priorScorer.scorePair(viewer, cand, scoringContext));
            }
            scored.sort(Comparator.comparingDouble(CompatibilityScoreResult::scoreS).reversed()
                    .thenComparing(CompatibilityScoreResult::userBId));
            result.put(
                    viewer.getUserId(),
                    scored.subList(0, Math.min(k, scored.size())).stream()
                            .map(CompatibilityScoreResult::userBId)
                            .toList()
            );
        }
        return result;
    }

    private AlgorithmSimulationMetrics evaluateAllocation(
            String algoName,
            Map<Long, List<Long>> picksByViewer,
            Map<Long, UserMatchingSnapshot> population,
            ScoringContext scoringContext,
            Map<String, Boolean> groundTruthDirectedLikes,
            int attentionInboundCapPerPerson
    ) {
        Map<Long, Integer> exposureCounts = new LinkedHashMap<>();
        for (Long uid : population.keySet()) {
            exposureCounts.put(uid, 0);
        }

        int totalPicks = 0;
        int viewersWithHit = 0;
        int viewersWithPicks = 0;
        int unconstrainedMutualCount = 0;
        double diversitySum = 0.0;
        int diversityUsers = 0;

        // Ghi nhận các lượt thích gửi đến từng ứng viên B để tính tỷ lệ Match thực tế dưới giới hạn chú ý (Attention Cap)
        Map<Long, List<Long>> inboundAdmirersByCandidate = new HashMap<>();

        for (Map.Entry<Long, List<Long>> entry : picksByViewer.entrySet()) {
            Long viewerId = entry.getKey();
            List<Long> cands = entry.getValue();
            if (cands == null || cands.isEmpty()) continue;

            viewersWithPicks++;
            boolean hasHit = false;

            for (Long candId : cands) {
                totalPicks++;
                exposureCounts.merge(candId, 1, Integer::sum);

                boolean aLikesB = Boolean.TRUE.equals(
                        groundTruthDirectedLikes.get(HardFilterContext.directedPairKey(viewerId, candId))
                );
                boolean bLikesA = Boolean.TRUE.equals(
                        groundTruthDirectedLikes.get(HardFilterContext.directedPairKey(candId, viewerId))
                );

                if (aLikesB) {
                    hasHit = true;
                    inboundAdmirersByCandidate.computeIfAbsent(candId, k -> new ArrayList<>()).add(viewerId);
                }
                if (aLikesB && bLikesA) {
                    unconstrainedMutualCount++;
                }
            }
            if (hasHit) viewersWithHit++;

            // Tính độ đa dạng nội tại (Intra-List Diversity = 1 - trung bình Cosine Similarity giữa các cặp trong 5 gợi ý)
            if (cands.size() >= 2) {
                double pairSimSum = 0.0;
                int pairCnt = 0;
                for (int i = 0; i < cands.size(); i++) {
                    for (int j = i + 1; j < cands.size(); j++) {
                        double sim = featureExtractor.computeCandidateSimilarity(
                                population.get(cands.get(i)),
                                population.get(cands.get(j)),
                                scoringContext
                        );
                        pairSimSum += sim;
                        pairCnt++;
                    }
                }
                diversitySum += (1.0 - (pairSimSum / pairCnt));
                diversityUsers++;
            }
        }

        // Mô phỏng giới hạn chú ý thực tế của con người: mỗi người mỗi ngày chỉ đủ thời gian xem xét tối đa attentionInboundCapPerPerson lượt thích gửi tới
        Set<String> realizedMutualPairs = new HashSet<>();
        int realizedDirectedMatches = 0;
        Random attentionRng = new Random(12345L);
        for (Map.Entry<Long, List<Long>> e : inboundAdmirersByCandidate.entrySet()) {
            Long receiverB = e.getKey();
            List<Long> admirers = new ArrayList<>(e.getValue());
            Collections.shuffle(admirers, attentionRng);
            List<Long> noticedAdmirers = admirers.subList(0, Math.min(attentionInboundCapPerPerson, admirers.size()));
            for (Long senderA : noticedAdmirers) {
                boolean bLikesA = Boolean.TRUE.equals(
                        groundTruthDirectedLikes.get(HardFilterContext.directedPairKey(receiverB, senderA))
                );
                if (bLikesA) {
                    realizedDirectedMatches++;
                    realizedMutualPairs.add(HardFilterContext.symmetricPairKey(senderA, receiverB));
                }
            }
        }

        double hitAt5 = viewersWithPicks > 0 ? (double) viewersWithHit / viewersWithPicks : 0.0;
        double unconstrainedMutualRate = totalPicks > 0 ? (double) unconstrainedMutualCount / totalPicks : 0.0;
        double realizedMutualRate = totalPicks > 0 ? (double) realizedDirectedMatches / totalPicks : 0.0;
        double gini = MatchingMetricsService.computeGiniCoefficient(exposureCounts.values());
        double coverage = MatchingMetricsService.computeCatalogCoverage(exposureCounts.values());
        int maxExp = exposureCounts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        double avgDiversity = diversityUsers > 0 ? diversitySum / diversityUsers : 0.0;

        return new AlgorithmSimulationMetrics(
                algoName,
                population.size(),
                totalPicks,
                FeatureExtractor.round4(hitAt5),
                FeatureExtractor.round4(unconstrainedMutualRate),
                FeatureExtractor.round4(realizedMutualRate),
                realizedMutualPairs.size(),
                FeatureExtractor.round4(gini),
                FeatureExtractor.round4(coverage),
                maxExp,
                FeatureExtractor.round4(avgDiversity)
        );
    }

    private void generateTrainAndHoldoutImpressionSlates(
            Map<Long, SyntheticUserAgent> agents,
            Map<Long, UserMatchingSnapshot> snapshots,
            HardFilterContext hardFilterContext,
            ScoringContext scoringContext,
            Random rng,
            List<LabeledImpressionSample> outTrainSamples,
            List<LabeledImpressionSample> outHoldoutSamples,
            List<List<LabeledImpressionSample>> outHoldoutSlates
    ) {
        List<Long> userIds = new ArrayList<>(agents.keySet());
        int splitIdx = (int) (userIds.size() * 0.65); // 65% người dùng cho Train, 35% người dùng hoàn toàn mới cho Holdout

        for (int idx = 0; idx < userIds.size(); idx++) {
            Long uid = userIds.get(idx);
            SyntheticUserAgent viewer = agents.get(uid);
            List<UserMatchingSnapshot> eligible = new ArrayList<>(
                    hardFilterService.filterCandidatesForDaily(viewer.snapshot(), snapshots.values(), hardFilterContext)
            );
            Collections.shuffle(eligible, rng);
            List<UserMatchingSnapshot> slateCandidates = eligible.subList(0, Math.min(15, eligible.size()));

            List<LabeledImpressionSample> userSlate = new ArrayList<>();
            for (UserMatchingSnapshot candSnap : slateCandidates) {
                SyntheticUserAgent candAgent = agents.get(candSnap.getUserId());
                FeatureExtractor.DirectionalFeatures dir = featureExtractor.extractDirectional(
                        viewer.snapshot(), candSnap, scoringContext
                );
                double[] vec = new double[LogisticScorer.FEATURE_ORDER.size()];
                for (int fIdx = 0; fIdx < LogisticScorer.FEATURE_ORDER.size(); fIdx++) {
                    vec[fIdx] = dir.features().getOrDefault(LogisticScorer.FEATURE_ORDER.get(fIdx), 0.0);
                }

                double pTrue = computeTrueLikeProbability(viewer, candAgent, scoringContext);
                int label = rng.nextDouble() < pTrue ? 1 : 0;
                LabeledImpressionSample sample = new LabeledImpressionSample(vec, label);

                if (idx < splitIdx) {
                    outTrainSamples.add(sample);
                } else {
                    outHoldoutSamples.add(sample);
                    userSlate.add(sample);
                }
            }

            if (idx >= splitIdx && !userSlate.isEmpty()) {
                outHoldoutSlates.add(userSlate);
            }
        }
    }

    private void exportComparisonSvgChart(
            Path outputPath,
            AlgorithmSimulationMetrics randomM,
            AlgorithmSimulationMetrics scoreM,
            AlgorithmSimulationMetrics fairM,
            TrainingEvaluationReport logReport,
            HitAtKComparisonReport hitReport
    ) throws IOException {
        if (outputPath.getParent() != null) {
            Files.createDirectories(outputPath.getParent());
        }

        StringBuilder svg = new StringBuilder();
        svg.append("<svg xmlns='http://www.w3.org/2000/svg' width='860' height='460' viewBox='0 0 860 460'>\n");
        svg.append("  <rect width='860' height='460' fill='#FFF8F0' rx='18'/>\n");
        svg.append("  <text x='32' y='42' font-family='sans-serif' font-size='20' font-weight='bold' fill='#13203C'>")
           .append("So Sanh Thuat Toan Goi Y &amp; Mo Hinh LogisticScorer (N=")
           .append(fairM.totalUsers()).append(")</text>\n");

        String[] metricLabels = {"Hit@5", "Realized Match", "Coverage", "Gini (Thap=Tot)", "Diversity"};
        double[] vRand = {randomM.hitAt5Rate(), randomM.realizedMutualMatchRateWithAttentionCap(), randomM.catalogCoverageRate(), randomM.exposureGiniCoefficient(), randomM.avgIntraListDiversity()};
        double[] vScore = {scoreM.hitAt5Rate(), scoreM.realizedMutualMatchRateWithAttentionCap(), scoreM.catalogCoverageRate(), scoreM.exposureGiniCoefficient(), scoreM.avgIntraListDiversity()};
        double[] vFair = {fairM.hitAt5Rate(), fairM.realizedMutualMatchRateWithAttentionCap(), fairM.catalogCoverageRate(), fairM.exposureGiniCoefficient(), fairM.avgIntraListDiversity()};

        int baseY = 330;
        int maxBarH = 210;
        svg.append("  <line x1='50' y1='").append(baseY).append("' x2='810' y2='").append(baseY).append("' stroke='#D6BE9A' stroke-width='2'/>\n");

        for (int g = 0; g < metricLabels.length; g++) {
            int gx = 75 + g * 148;
            drawBar(svg, gx, baseY, maxBarH, vRand[g], "#94A3B8");
            drawBar(svg, gx + 32, baseY, maxBarH, vScore[g], "#D13A55");
            drawBar(svg, gx + 64, baseY, maxBarH, vFair[g], "#1F5FD9");
            svg.append("  <text x='").append(gx + 48).append("' y='").append(baseY + 24)
               .append("' text-anchor='middle' font-family='sans-serif' font-size='12' font-weight='bold' fill='#13203C'>")
               .append(metricLabels[g]).append("</text>\n");
        }

        // Legend & Logistic Summary Footer
        svg.append("  <rect x='50' y='375' width='760' height='62' rx='12' fill='#FFEFD6' stroke='#E8D6BC'/>\n");
        svg.append("  <text x='70' y='400' font-family='sans-serif' font-size='13' font-weight='bold' fill='#13203C'>")
           .append("Chu thich: [Xam] Pure Random   |   [Hong #D13A55] Score S(A,B) Uncapped   |   [Xanh #1F5FD9] S(A,B) + Fair Cap + MMR + Softmax</text>\n");
        svg.append("  <text x='70' y='423' font-family='sans-serif' font-size='13' fill='#435068'>")
           .append(String.format(Locale.US,
                   "Holdout LogisticScorer vs PriorWeightsScorer -> ROC-AUC: %.4f vs %.4f | Holdout Hit@5: %.4f vs %.4f (Random: %.4f)",
                   logReport.logisticRocAuc(), logReport.priorRocAuc(),
                   hitReport.logisticHitAtK(), hitReport.priorHitAtK(), hitReport.randomHitAtK()))
           .append("</text>\n");
        svg.append("</svg>\n");

        Files.writeString(outputPath, svg.toString(), StandardCharsets.UTF_8);
    }

    private static void drawBar(StringBuilder svg, int x, int baseY, int maxH, double val, String color) {
        int h = (int) Math.round(Math.max(0.0, Math.min(1.0, val)) * maxH);
        int y = baseY - h;
        svg.append("  <rect x='").append(x).append("' y='").append(y)
           .append("' width='26' height='").append(h).append("' rx='4' fill='").append(color).append("'/>\n");
        svg.append("  <text x='").append(x + 13).append("' y='").append(y - 5)
           .append("' text-anchor='middle' font-family='sans-serif' font-size='10' fill='#13203C'>")
           .append(String.format(Locale.US, "%.2f", val)).append("</text>\n");
    }
}
