package com.matching.server.qa.eval;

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
import com.matching.server.matching.scoring.LogisticScorer.LabeledImpressionSample;
import com.matching.server.matching.scoring.LogisticScorer.TrainingEvaluationReport;
import com.matching.server.matching.scoring.PriorWeightsScorer;
import com.matching.server.matching.scoring.ScoringService;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * BƯỚC 3 - ĐÁNH GIÁ CHẤT LƯỢNG THUẬT TOÁN ĐỊNH LƯỢNG (30 HẠT GIỐNG + KIỂM ĐỊNH THỐNG KÊ + SPEED DATING NGOẠI TUYẾN)
 * - So sánh 5 phương án: (a) Random, (b) Most Popular, (c) PriorWeightsScorer, (d) Proposed Full (Cap+MMR+Softmax), (e) LogisticScorer Full
 * - Kiểm định Bootstrap 95% CI (2.000 mẫu) & Wilcoxon Signed-Rank p-value trên 30 hạt giống (seed = 1001..1030)
 * - Đa quy mô N=5,10,30,100,1000 & lệch giới tính 50:50, 70:30, 85:15 & Cold Start / Bot / Ghost
 * - Đánh giá Live Connect (30 seeds), Sensitivity Analysis, Feature Ablation Study
 * - Kiểm chứng ngoại tuyến trên dữ liệu công khai SpeedDating.arff (Waves 1..14 Train -> Waves 15..21 Test, 0 rò rỉ)
 */
class QaAlgorithmStatisticalEvaluationTest {

    private static final String[] COMMON_TAGS = {"music", "coffee", "travel", "movie", "foodie"};
    private static final String[] NICHE_TAGS = {
            "coding", "photography", "art", "books", "cooking", "cats",
            "badminton", "guitar", "gaming", "fitness", "hiking", "design", "languages", "yoga", "boardgames"
    };
    private static final String[] Q_CODES = {"q_weekend", "q_communication", "q_planning", "q_social_energy", "q_conflict"};

    record AgentTruth(UserMatchingSnapshot snap, double[] latent, double appeal, boolean isNewUser, boolean isBot, boolean isGhost) {}

    record RunMetrics(
            double hitAt5,
            double ndcgAt5,
            double rawMutualLikeRate,
            double realizedMutualMatchRate,
            double gini,
            double coverage,
            double zeroExposureRate,
            int maxExposure,
            double diversity
    ) {}

    record PairedStatResult(
            double meanA, double sdA,
            double meanB, double sdB,
            double meanDiff, double ciLow95, double ciHigh95,
            double wilcoxonPValue, boolean significantNotZero
    ) {}

    @Test
    void testComprehensive30SeedsEvaluationMultiScaleSensitivityAblationAndSpeedDating() throws Exception {
        Path resultsDir = Path.of("..", "qa-evaluation", "results");
        Files.createDirectories(resultsDir);

        // 1. SO SÁNH 5 BASELINE TRÊN 30 HẠT GIỐNG (N=100, cùng điều kiện & bộ lọc cứng)
        StringBuilder seedsCsv = new StringBuilder();
        seedsCsv.append("seed,algorithm,hitAt5,ndcgAt5,rawMutualRate,realizedMatchRate,gini,coverage,zeroExposureRate,maxExposure,diversity\n");

        Map<String, List<RunMetrics>> history30 = new LinkedHashMap<>();
        String[] algos = {"a_Random", "b_MostPopular", "c_PriorScoreOnly", "d_ProposedFairMmrSoftmax", "e_LogisticFairMmrSoftmax"};
        for (String a : algos) history30.put(a, new ArrayList<>());

        List<Double> aucLog30 = new ArrayList<>();
        List<Double> aucPrior30 = new ArrayList<>();

        for (int s = 0; s < 30; s++) {
            long seed = 1001L + s;
            EvalBundle b = evaluate5AlgosSinglePopulation(100, 0.50, false, false, false, seed);
            for (String a : algos) {
                RunMetrics m = b.metricsByAlgo.get(a);
                history30.get(a).add(m);
                seedsCsv.append(String.format(Locale.US, "%d,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%d,%.4f%n",
                        seed, a, m.hitAt5, m.ndcgAt5, m.rawMutualLikeRate, m.realizedMutualMatchRate,
                        m.gini, m.coverage, m.zeroExposureRate, m.maxExposure, m.diversity));
            }
            aucLog30.add(b.logisticAuc);
            aucPrior30.add(b.priorAuc);
        }
        Files.writeString(resultsDir.resolve("eval_30seeds_daily_raw.csv"), seedsCsv.toString(), StandardCharsets.UTF_8);

        // Tổng hợp Paired Bootstrap 95% CI & Wilcoxon test cho (d) vs (a), (d) vs (b), (d) vs (c), và (e) vs (c)/(d)
        StringBuilder statsSummary = new StringBuilder();
        statsSummary.append("comparison,metric,meanA,sdA,meanB,sdB,meanDiff_A_minus_B,ci95_low,ci95_high,wilcoxon_p,significant_ci_excludes_0\n");

        record PairDef(String label, String algoA, String algoB) {}
        List<PairDef> pairs = List.of(
                new PairDef("Proposed(d)_vs_Random(a)", "d_ProposedFairMmrSoftmax", "a_Random"),
                new PairDef("Proposed(d)_vs_MostPopular(b)", "d_ProposedFairMmrSoftmax", "b_MostPopular"),
                new PairDef("Proposed(d)_vs_PriorOnly(c)", "d_ProposedFairMmrSoftmax", "c_PriorScoreOnly"),
                new PairDef("Logistic(e)_vs_Proposed(d)", "e_LogisticFairMmrSoftmax", "d_ProposedFairMmrSoftmax"),
                new PairDef("Logistic(e)_vs_Random(a)", "e_LogisticFairMmrSoftmax", "a_Random")
        );

        for (PairDef pd : pairs) {
            List<RunMetrics> listA = history30.get(pd.algoA);
            List<RunMetrics> listB = history30.get(pd.algoB);
            appendStatRow(statsSummary, pd.label, "hitAt5",
                    listA.stream().map(RunMetrics::hitAt5).toList(), listB.stream().map(RunMetrics::hitAt5).toList(), 2026L);
            appendStatRow(statsSummary, pd.label, "ndcgAt5",
                    listA.stream().map(RunMetrics::ndcgAt5).toList(), listB.stream().map(RunMetrics::ndcgAt5).toList(), 2027L);
            appendStatRow(statsSummary, pd.label, "realizedMatchRate",
                    listA.stream().map(RunMetrics::realizedMutualMatchRate).toList(), listB.stream().map(RunMetrics::realizedMutualMatchRate).toList(), 2028L);
            appendStatRow(statsSummary, pd.label, "gini",
                    listA.stream().map(RunMetrics::gini).toList(), listB.stream().map(RunMetrics::gini).toList(), 2029L);
            appendStatRow(statsSummary, pd.label, "coverage",
                    listA.stream().map(RunMetrics::coverage).toList(), listB.stream().map(RunMetrics::coverage).toList(), 2030L);
            appendStatRow(statsSummary, pd.label, "diversity",
                    listA.stream().map(RunMetrics::diversity).toList(), listB.stream().map(RunMetrics::diversity).toList(), 2031L);
        }
        PairedStatResult aucStat = computePairedStats(aucLog30, aucPrior30, 2032L);
        statsSummary.append(String.format(Locale.US,
                "Logistic_vs_Prior_AUC_30seeds,rocAuc,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.6f,%s%n",
                aucStat.meanA, aucStat.sdA, aucStat.meanB, aucStat.sdB, aucStat.meanDiff,
                aucStat.ciLow95, aucStat.ciHigh95, aucStat.wilcoxonPValue, aucStat.significantNotZero));
        Files.writeString(resultsDir.resolve("eval_30seeds_paired_stats.csv"), statsSummary.toString(), StandardCharsets.UTF_8);

        // Kiểm chứng tiêu chí ĐẠT/KHÔNG ĐẠT đã khóa:
        PairedStatResult dVsRandHit = computePairedStats(
                history30.get("d_ProposedFairMmrSoftmax").stream().map(RunMetrics::hitAt5).toList(),
                history30.get("a_Random").stream().map(RunMetrics::hitAt5).toList(), 3001L);
        PairedStatResult dVsRandNdcg = computePairedStats(
                history30.get("d_ProposedFairMmrSoftmax").stream().map(RunMetrics::ndcgAt5).toList(),
                history30.get("a_Random").stream().map(RunMetrics::ndcgAt5).toList(), 3002L);
        PairedStatResult dVsPopRealized = computePairedStats(
                history30.get("d_ProposedFairMmrSoftmax").stream().map(RunMetrics::realizedMutualMatchRate).toList(),
                history30.get("b_MostPopular").stream().map(RunMetrics::realizedMutualMatchRate).toList(), 3003L);
        PairedStatResult dVsScoreGini = computePairedStats(
                history30.get("d_ProposedFairMmrSoftmax").stream().map(RunMetrics::gini).toList(),
                history30.get("c_PriorScoreOnly").stream().map(RunMetrics::gini).toList(), 3004L);

        assertTrue(dVsRandHit.significantNotZero && dVsRandHit.meanDiff > 0, "Proposed(d) phải vượt Random(a) về Hit@5 có ý nghĩa thống kê");
        assertTrue(dVsRandNdcg.significantNotZero && dVsRandNdcg.meanDiff > 0, "Proposed(d) phải vượt Random(a) về NDCG@5 có ý nghĩa thống kê");
        assertTrue(dVsPopRealized.meanDiff >= 0 || !dVsPopRealized.significantNotZero, "Proposed(d) không được tệ hơn MostPopular về realized match");
        assertTrue(dVsScoreGini.meanDiff < 0, "Gini của Proposed(d) phải thấp hơn ScoreOnly(c)");

        // 2. ĐA QUY MÔ (N=5,10,30,100,1000) + LỆCH GIỚI TÍNH (50:50, 70:30, 85:15) + COLD START / BOT / GHOST
        StringBuilder scenarioCsv = new StringBuilder();
        scenarioCsv.append("scenario,N,femaleRatio,algo,hitAt5,ndcgAt5,realizedMatchRate,gini,coverage,zeroExposureRate,maxExposure\n");

        // Quy mô N = 5, 10, 30, 100 (10 seeds mỗi mức), N = 1000 (3 seeds)
        for (int n : new int[]{5, 10, 30, 100, 1000}) {
            int reps = (n == 1000) ? 2 : 10;
            for (String a : List.of("a_Random", "b_MostPopular", "c_PriorScoreOnly", "d_ProposedFairMmrSoftmax")) {
                List<RunMetrics> ms = new ArrayList<>();
                for (int r = 0; r < reps; r++) {
                    ms.add(evaluateSingleAlgoMultiScale(n, 0.50, false, false, false, a, 5000L + n + r));
                }
                appendAvgScenario(scenarioCsv, "SCALE_" + n, n, 0.50, a, ms);
            }
        }
        // Tỉ lệ giới tính lệch ở N=100 (50:50, 70:30, 85:15)
        for (double fRatio : new double[]{0.50, 0.70, 0.85}) {
            for (String a : List.of("a_Random", "c_PriorScoreOnly", "d_ProposedFairMmrSoftmax")) {
                List<RunMetrics> ms = new ArrayList<>();
                for (int r = 0; r < 10; r++) {
                    ms.add(evaluateSingleAlgoMultiScale(100, fRatio, false, false, false, a, 6000L + Math.round(fRatio * 100) + r));
                }
                appendAvgScenario(scenarioCsv, "SKEW_" + Math.round(fRatio * 100), 100, fRatio, a, ms);
            }
        }
        // Kịch bản đặc thù: ColdStart, BotSpam, Ghost
        for (String special : List.of("COLD_START", "BOT_SPAM", "GHOST_PROFILES")) {
            for (String a : List.of("a_Random", "c_PriorScoreOnly", "d_ProposedFairMmrSoftmax")) {
                List<RunMetrics> ms = new ArrayList<>();
                for (int r = 0; r < 10; r++) {
                    ms.add(evaluateSingleAlgoMultiScale(100, 0.50,
                            "COLD_START".equals(special), "BOT_SPAM".equals(special), "GHOST_PROFILES".equals(special),
                            a, 7000L + r));
                }
                appendAvgScenario(scenarioCsv, special, 100, 0.50, a, ms);
            }
        }
        Files.writeString(resultsDir.resolve("eval_multiscale_skew_scenarios.csv"), scenarioCsv.toString(), StandardCharsets.UTF_8);

        // 3. MÔ PHỎNG LIVE CONNECT TRÊN 30 HẠT GIỐNG (Động theta0=0.65->0.40 + Starvation beta=0.30 vs Static theta0=0.65, beta=0)
        StringBuilder connectCsv = new StringBuilder();
        connectCsv.append("seed,strategy,waitP50_s,waitP95_s,proposalAcceptRate,timeoutFailRate,substantiveConvRate\n");
        List<Double> dynP95 = new ArrayList<>(), statP95 = new ArrayList<>();
        List<Double> dynFail = new ArrayList<>(), statFail = new ArrayList<>();
        List<Double> dynConv = new ArrayList<>(), statConv = new ArrayList<>();
        for (int s = 0; s < 30; s++) {
            long seed = 8001L + s;
            LiveConnectSimMetrics dyn = simulateLiveConnectQueue(60, 0.65, 0.40, 0.005, 0.30, seed);
            LiveConnectSimMetrics sta = simulateLiveConnectQueue(60, 0.65, 0.65, 0.0, 0.0, seed);
            connectCsv.append(String.format(Locale.US, "%d,Adaptive_Theta_Starvation,%.2f,%.2f,%.4f,%.4f,%.4f%n",
                    seed, dyn.p50WaitS, dyn.p95WaitS, dyn.acceptRate, dyn.timeoutRate, dyn.substantiveRate));
            connectCsv.append(String.format(Locale.US, "%d,Static_NoRelax_NoBeta,%.2f,%.2f,%.4f,%.4f,%.4f%n",
                    seed, sta.p50WaitS, sta.p95WaitS, sta.acceptRate, sta.timeoutRate, sta.substantiveRate));
            dynP95.add(dyn.p95WaitS); statP95.add(sta.p95WaitS);
            dynFail.add(dyn.timeoutRate); statFail.add(sta.timeoutRate);
            dynConv.add(dyn.substantiveRate); statConv.add(sta.substantiveRate);
        }
        Files.writeString(resultsDir.resolve("eval_30seeds_live_connect.csv"), connectCsv.toString(), StandardCharsets.UTF_8);

        StringBuilder lcStatsCsv = new StringBuilder();
        lcStatsCsv.append("comparison,metric,meanA,sdA,meanB,sdB,meanDiff_A_minus_B,ci95_low,ci95_high,wilcoxon_p,significant_ci_excludes_0\n");
        appendStatRow(lcStatsCsv, "Adaptive_vs_Static_LiveConnect", "waitP95_s", dynP95, statP95, 8101L);
        appendStatRow(lcStatsCsv, "Adaptive_vs_Static_LiveConnect", "timeoutFailRate", dynFail, statFail, 8102L);
        appendStatRow(lcStatsCsv, "Adaptive_vs_Static_LiveConnect", "substantiveConvRate", dynConv, statConv, 8103L);
        Files.writeString(resultsDir.resolve("eval_30seeds_live_connect_stats.csv"), lcStatsCsv.toString(), StandardCharsets.UTF_8);

        // 4. SENSITIVITY ANALYSIS & FEATURE ABLATION STUDY
        StringBuilder sensCsv = new StringBuilder();
        sensCsv.append("paramName,paramValue,hitAt5,ndcgAt5,gini,coverage,diversity\n");
        for (double lam : new double[]{0.30, 0.50, 0.70, 0.90, 1.00}) {
            RunMetrics m = runSensitivityDaily(lam, 0.15, 8, 9101L);
            sensCsv.append(String.format(Locale.US, "mmrLambda,%.2f,%.4f,%.4f,%.4f,%.4f,%.4f%n",
                    lam, m.hitAt5, m.ndcgAt5, m.gini, m.coverage, m.diversity));
        }
        for (double temp : new double[]{0.05, 0.15, 0.35, 0.80}) {
            RunMetrics m = runSensitivityDaily(0.70, temp, 8, 9201L);
            sensCsv.append(String.format(Locale.US, "softmaxTemp,%.2f,%.4f,%.4f,%.4f,%.4f,%.4f%n",
                    temp, m.hitAt5, m.ndcgAt5, m.gini, m.coverage, m.diversity));
        }
        for (int cap : new int[]{4, 6, 8, 12, 100}) {
            RunMetrics m = runSensitivityDaily(0.70, 0.15, cap, 9301L);
            sensCsv.append(String.format(Locale.US, "dailyExposureCap,%d,%.4f,%.4f,%.4f,%.4f,%.4f%n",
                    cap, m.hitAt5, m.ndcgAt5, m.gini, m.coverage, m.diversity));
        }
        Files.writeString(resultsDir.resolve("eval_sensitivity.csv"), sensCsv.toString(), StandardCharsets.UTF_8);

        String ablationCsv = runFeatureAblationStudy(20, 9501L);
        Files.writeString(resultsDir.resolve("eval_feature_ablation.csv"), ablationCsv, StandardCharsets.UTF_8);

        // 5. KIỂM CHỨNG NGOẠI TUYẾN TRÊN DỮ LIỆU CÔNG KHAI COLUMBIA SPEED DATING (OpenML 40536)
        Path speedArff = Path.of("..", "qa-evaluation", "datasets", "SpeedDating.arff");
        if (Files.exists(speedArff)) {
            String sdReport = evaluateOfflineSpeedDatingDataset(speedArff);
            Files.writeString(resultsDir.resolve("eval_speed_dating_offline.csv"), sdReport, StandardCharsets.UTF_8);
        }
    }

    // ==================== HỖ TRỢ ĐÁNH GIÁ 5 THUẬT TOÁN ====================

    private record EvalBundle(Map<String, RunMetrics> metricsByAlgo, double logisticAuc, double priorAuc) {}

    private EvalBundle evaluate5AlgosSinglePopulation(
            int n, double femaleRatio, boolean coldStart, boolean hasBots, boolean hasGhosts, long seed
    ) {
        Random rng = new Random(seed);
        MatchingProperties props = new MatchingProperties();
        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer priorScorer = new PriorWeightsScorer(ext, props);
        LogisticScorer logisticScorer = new LogisticScorer(ext, props);
        HardFilterService hf = new HardFilterService(props);
        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 10, 0);

        Map<Long, AgentTruth> agents = generateAgents(n, femaleRatio, coldStart, hasBots, hasGhosts, now, rng);
        Map<Long, UserMatchingSnapshot> snaps = new LinkedHashMap<>();
        agents.forEach((k, v) -> snaps.put(k, v.snap));

        Map<Long, List<UserMatchingSnapshot>> likedHist = coldStart ? Map.of() : buildInitialHistory(agents, rng);
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(snaps.values()), likedHist, now);
        HardFilterContext hCtx = new HardFilterContext(n, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        // Ground-truth likes cho toàn cặp trong test population
        Map<String, Boolean> trueLikes = new HashMap<>();
        Map<Long, Integer> oraclePopularity = new HashMap<>();
        for (AgentTruth a : agents.values()) {
            for (AgentTruth b : agents.values()) {
                if (a.snap.getUserId().equals(b.snap.getUserId())) continue;
                double p = trueLikeProbability(a, b, ext, sCtx);
                boolean liked = a.isBot ? true : (rng.nextDouble() < p);
                trueLikes.put(HardFilterContext.directedPairKey(a.snap.getUserId(), b.snap.getUserId()), liked);
                if (liked) oraclePopularity.merge(b.snap.getUserId(), 1, Integer::sum);
            }
        }

        // Huấn luyện LogisticScorer trên QUẦN THỂ ĐỘC LẬP KHÁC (User-Disjoint Training Cohort N=100, khác seed!)
        List<LabeledImpressionSample> trainSamples = generateIndependentTrainCohort(100, ext, hf, now, seed + 50000L);
        List<LabeledImpressionSample> evalAucSamples = buildPairwiseAucSamples(agents, snaps, hf, hCtx, ext, sCtx, rng);
        TrainingEvaluationReport logReport = logisticScorer.trainAndEvaluateHoldout(trainSamples, evalAucSamples, trainSamples.size() + evalAucSamples.size());
        logisticScorer.setActivated(true);

        Map<String, RunMetrics> out = new LinkedHashMap<>();
        out.put("a_Random", computeMetrics(runRandom(snaps, hf, hCtx, 5, rng), snaps, ext, sCtx, trueLikes, 8));
        out.put("b_MostPopular", computeMetrics(runMostPopular(snaps, hf, hCtx, oraclePopularity, 5), snaps, ext, sCtx, trueLikes, 8));
        out.put("c_PriorScoreOnly", computeMetrics(runUncappedScore(snaps, hf, hCtx, sCtx, priorScorer, 5), snaps, ext, sCtx, trueLikes, 8));
        GreedyCappedMmrDailyPickAllocator propAlloc = new GreedyCappedMmrDailyPickAllocator(hf, priorScorer, ext, props);
        out.put("d_ProposedFairMmrSoftmax", computeMetrics(toIdMap(propAlloc.allocateDailyBatch(snaps, hCtx, sCtx, Map.of(), seed + 11)), snaps, ext, sCtx, trueLikes, 8));
        GreedyCappedMmrDailyPickAllocator logAlloc = new GreedyCappedMmrDailyPickAllocator(hf, logisticScorer, ext, props);
        out.put("e_LogisticFairMmrSoftmax", computeMetrics(toIdMap(logAlloc.allocateDailyBatch(snaps, hCtx, sCtx, Map.of(), seed + 22)), snaps, ext, sCtx, trueLikes, 8));

        return new EvalBundle(out, logReport.logisticRocAuc(), logReport.priorRocAuc());
    }

    private RunMetrics evaluateSingleAlgoMultiScale(
            int n, double femaleRatio, boolean coldStart, boolean hasBots, boolean hasGhosts, String algo, long seed
    ) {
        Random rng = new Random(seed);
        MatchingProperties props = new MatchingProperties();
        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
        HardFilterService hf = new HardFilterService(props);
        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 10, 0);

        Map<Long, AgentTruth> agents = generateAgents(n, femaleRatio, coldStart, hasBots, hasGhosts, now, rng);
        Map<Long, UserMatchingSnapshot> snaps = new LinkedHashMap<>();
        agents.forEach((k, v) -> snaps.put(k, v.snap));
        Map<Long, List<UserMatchingSnapshot>> likedHist = coldStart ? Map.of() : buildInitialHistory(agents, rng);
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(snaps.values()), likedHist, now);
        HardFilterContext hCtx = new HardFilterContext(n, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        Map<String, Boolean> trueLikes = new HashMap<>();
        Map<Long, Integer> oraclePop = new HashMap<>();
        for (AgentTruth a : agents.values()) {
            for (AgentTruth b : agents.values()) {
                if (a.snap.getUserId().equals(b.snap.getUserId())) continue;
                if (!hf.passesReciprocalDemographicFilter(a.snap, b.snap)) continue;
                boolean liked = a.isBot || rng.nextDouble() < trueLikeProbability(a, b, ext, sCtx);
                trueLikes.put(HardFilterContext.directedPairKey(a.snap.getUserId(), b.snap.getUserId()), liked);
                if (liked) oraclePop.merge(b.snap.getUserId(), 1, Integer::sum);
            }
        }

        Map<Long, List<Long>> alloc = switch (algo) {
            case "a_Random" -> runRandom(snaps, hf, hCtx, 5, rng);
            case "b_MostPopular" -> runMostPopular(snaps, hf, hCtx, oraclePop, 5);
            case "c_PriorScoreOnly" -> runUncappedScore(snaps, hf, hCtx, sCtx, scorer, 5);
            default -> {
                GreedyCappedMmrDailyPickAllocator fair = new GreedyCappedMmrDailyPickAllocator(hf, scorer, ext, props);
                yield toIdMap(fair.allocateDailyBatch(snaps, hCtx, sCtx, Map.of(), seed + 99));
            }
        };
        return computeMetrics(alloc, snaps, ext, sCtx, trueLikes, 8);
    }

    private List<LabeledImpressionSample> generateIndependentTrainCohort(
            int n, FeatureExtractor ext, HardFilterService hf, LocalDateTime now, long seed
    ) {
        Random rng = new Random(seed);
        Map<Long, AgentTruth> trainAgents = generateAgents(n, 0.50, false, false, false, now, rng);
        Map<Long, UserMatchingSnapshot> snaps = new LinkedHashMap<>();
        trainAgents.forEach((k, v) -> snaps.put(k, v.snap));
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(snaps.values()), buildInitialHistory(trainAgents, rng), now);
        HardFilterContext hCtx = new HardFilterContext(n, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        List<LabeledImpressionSample> samples = new ArrayList<>();
        for (AgentTruth a : trainAgents.values()) {
            List<UserMatchingSnapshot> elig = new ArrayList<>(hf.filterCandidatesForDaily(a.snap, snaps.values(), hCtx));
            Collections.shuffle(elig, rng);
            for (UserMatchingSnapshot bSnap : elig.subList(0, Math.min(15, elig.size()))) {
                double[] vec = toFeatureVec(ext.extractDirectional(a.snap, bSnap, sCtx).features());
                double p = trueLikeProbability(a, trainAgents.get(bSnap.getUserId()), ext, sCtx);
                samples.add(new LabeledImpressionSample(vec, rng.nextDouble() < p ? 1 : 0));
            }
        }
        return samples;
    }

    private List<LabeledImpressionSample> buildPairwiseAucSamples(
            Map<Long, AgentTruth> agents, Map<Long, UserMatchingSnapshot> snaps,
            HardFilterService hf, HardFilterContext hCtx, FeatureExtractor ext, ScoringContext sCtx, Random rng
    ) {
        List<LabeledImpressionSample> samples = new ArrayList<>();
        for (AgentTruth a : agents.values()) {
            List<UserMatchingSnapshot> elig = new ArrayList<>(hf.filterCandidatesForDaily(a.snap, snaps.values(), hCtx));
            Collections.shuffle(elig, rng);
            for (UserMatchingSnapshot bSnap : elig.subList(0, Math.min(12, elig.size()))) {
                double[] vec = toFeatureVec(ext.extractDirectional(a.snap, bSnap, sCtx).features());
                double p = trueLikeProbability(a, agents.get(bSnap.getUserId()), ext, sCtx);
                samples.add(new LabeledImpressionSample(vec, rng.nextDouble() < p ? 1 : 0));
            }
        }
        return samples;
    }

    private Map<Long, AgentTruth> generateAgents(
            int n, double femaleRatio, boolean coldStart, boolean hasBots, boolean hasGhosts, LocalDateTime now, Random rng
    ) {
        return generateAgents(n, femaleRatio, coldStart, hasBots, hasGhosts, false, now, rng);
    }

    private Map<Long, AgentTruth> generateAgents(
            int n, double femaleRatio, boolean coldStart, boolean hasBots, boolean hasGhosts,
            boolean forceAllOnline, LocalDateTime now, Random rng
    ) {
        double[][] centers = {
                {0.95, 0.08, 0.92, 0.10, 0.85, 0.15},
                {0.10, 0.95, 0.15, 0.85, 0.12, 0.90},
                {0.12, 0.15, 0.88, 0.92, 0.90, 0.10},
                {0.85, 0.88, 0.10, 0.15, 0.15, 0.92}
        };
        RelationshipGoal[] goals = RelationshipGoal.values();
        int numFemale = Math.max(1, Math.min(n - 1, (int) Math.round(n * femaleRatio)));
        Map<Long, AgentTruth> map = new LinkedHashMap<>();

        for (long uid = 1; uid <= n; uid++) {
            boolean female = uid <= numFemale;
            Gender g = female ? Gender.FEMALE : Gender.MALE;
            Gender pref = female ? Gender.MALE : Gender.FEMALE;
            int age = 20 + rng.nextInt(9);
            int cluster = (int) (uid % centers.length);
            boolean superstar = (uid % 10 == 0);
            boolean isBot = hasBots && (uid % 20 == 1);
            boolean isGhost = hasGhosts && !isBot && (uid % 7 == 0);
            boolean isNew = coldStart && (uid % 3 == 0);

            double[] latent = new double[6];
            for (int d = 0; d < 6; d++) {
                latent[d] = FeatureExtractor.clamp01(centers[cluster][d] + rng.nextGaussian() * 0.12);
            }

            Map<String, String> interests = new LinkedHashMap<>();
            interests.put(COMMON_TAGS[rng.nextInt(COMMON_TAGS.length)], "Common");
            if (superstar) {
                for (String c : COMMON_TAGS) interests.put(c, c);
            }
            int baseN = (cluster * 3) % NICHE_TAGS.length;
            interests.put(NICHE_TAGS[baseN], NICHE_TAGS[baseN]);
            interests.put(NICHE_TAGS[(baseN + 1) % NICHE_TAGS.length], NICHE_TAGS[(baseN + 1) % NICHE_TAGS.length]);

            Map<String, QuestionAnswerValue> qa = new LinkedHashMap<>();
            if (!isNew) {
                for (int q = 0; q < Q_CODES.length; q++) {
                    qa.put(Q_CODES[q], new QuestionAnswerValue(Math.max(1, Math.min(5, (int) Math.round(1 + latent[q] * 4))), q < 2 ? 3 : 2));
                }
            }

            long offlineH = forceAllOnline ? 0 : (superstar ? 0 : (isGhost ? 48 + rng.nextInt(48) : rng.nextInt(36)));
            double resp = isGhost ? 0.05 : (superstar ? 0.95 : (0.20 + 0.75 * rng.nextDouble()));
            double comp = isNew ? 0.45 : (superstar ? 1.0 : (0.55 + 0.45 * rng.nextDouble()));

            UserMatchingSnapshot snap = new UserMatchingSnapshot(
                    uid, "eval_" + uid, "Eval " + uid, age, g, "Bio", null, pref, 18, 34,
                    superstar ? RelationshipGoal.SERIOUS_DATING : goals[(cluster + (rng.nextDouble() < 0.75 ? 0 : 1)) % goals.length],
                    interests, qa, now.minusHours(offlineH), resp, comp,
                    now.minusDays(isNew ? 1 : (10 + rng.nextInt(20))), forceAllOnline || offlineH == 0
            );
            map.put(uid, new AgentTruth(snap, latent, superstar ? 1.0 : rng.nextDouble(), isNew, isBot, isGhost));
        }
        return map;
    }

    private Map<Long, List<UserMatchingSnapshot>> buildInitialHistory(Map<Long, AgentTruth> agents, Random rng) {
        Map<Long, List<UserMatchingSnapshot>> hist = new HashMap<>();
        for (AgentTruth v : agents.values()) {
            List<UserMatchingSnapshot> liked = new ArrayList<>();
            for (AgentTruth c : agents.values()) {
                if (c.snap.getUserId().equals(v.snap.getUserId())) continue;
                if (c.snap.getGender() != v.snap.getPreferredGender()) continue;
                if (FeatureExtractor.cosineSimilarity(v.latent, c.latent) > 0.90 && rng.nextDouble() < 0.5) {
                    liked.add(c.snap);
                    if (liked.size() >= 3) break;
                }
            }
            hist.put(v.snap.getUserId(), liked);
        }
        return hist;
    }

    private double trueLikeProbability(AgentTruth a, AgentTruth b, FeatureExtractor ext, ScoringContext ctx) {
        Map<String, Double> f = ext.extractDirectional(a.snap, b.snap, ctx).features();
        double latentSim = FeatureExtractor.cosineSimilarity(a.latent, b.latent);
        double ghostPenalty = b.isGhost ? -1.4 : 0.0;
        double z = -5.80
                + 0.85 * f.get(FeatureExtractor.FEAT_INTERESTS)
                + 3.20 * f.get(FeatureExtractor.FEAT_QUESTIONNAIRE)
                + 1.30 * f.get(FeatureExtractor.FEAT_RELATIONSHIP_GOAL)
                + 0.90 * f.get(FeatureExtractor.FEAT_LEARNED_AFFINITY)
                + 2.80 * f.get(FeatureExtractor.FEAT_ACTIVITY)
                + 2.40 * f.get(FeatureExtractor.FEAT_RESPONSE_RATE)
                + 0.15 * f.get(FeatureExtractor.FEAT_PROFILE_COMPLETION)
                + 0.65 * latentSim
                + ghostPenalty;
        return LogisticScorer.sigmoid(z);
    }

    private RunMetrics computeMetrics(
            Map<Long, List<Long>> alloc,
            Map<Long, UserMatchingSnapshot> snaps,
            FeatureExtractor ext,
            ScoringContext ctx,
            Map<String, Boolean> trueLikes,
            int attentionCap
    ) {
        Map<Long, Integer> exposure = new LinkedHashMap<>();
        snaps.keySet().forEach(id -> exposure.put(id, 0));
        Map<Long, List<Long>> inboundAdmirers = new HashMap<>();

        int totalPicks = 0, viewersWithPicks = 0, hits = 0, rawMutual = 0;
        double ndcgSum = 0.0, divSum = 0.0;
        int divCnt = 0;

        for (Map.Entry<Long, List<Long>> e : alloc.entrySet()) {
            Long vid = e.getKey();
            List<Long> cands = e.getValue();
            if (cands == null || cands.isEmpty()) continue;
            viewersWithPicks++;

            boolean hit = false;
            double dcg = 0.0;
            for (int r = 0; r < cands.size(); r++) {
                Long cid = cands.get(r);
                totalPicks++;
                exposure.merge(cid, 1, Integer::sum);

                boolean aLikesB = Boolean.TRUE.equals(trueLikes.get(HardFilterContext.directedPairKey(vid, cid)));
                boolean bLikesA = Boolean.TRUE.equals(trueLikes.get(HardFilterContext.directedPairKey(cid, vid)));
                if (aLikesB) {
                    hit = true;
                    inboundAdmirers.computeIfAbsent(cid, k -> new ArrayList<>()).add(vid);
                }
                if (aLikesB && bLikesA) rawMutual++;

                double rel = (aLikesB && bLikesA) ? 2.0 : (aLikesB ? 1.0 : 0.0);
                dcg += rel / (Math.log(r + 2) / Math.log(2));
            }
            if (hit) hits++;
            double idcg = computeIdealDcg(cands.size());
            ndcgSum += idcg > 0 ? dcg / idcg : 0.0;

            if (cands.size() >= 2) {
                double simSum = 0.0;
                int p = 0;
                for (int i = 0; i < cands.size(); i++) {
                    for (int j = i + 1; j < cands.size(); j++) {
                        simSum += ext.computeCandidateSimilarity(snaps.get(cands.get(i)), snaps.get(cands.get(j)), ctx);
                        p++;
                    }
                }
                divSum += 1.0 - (simSum / p);
                divCnt++;
            }
        }

        Random attRng = new Random(12345L);
        int realizedMatches = 0;
        for (Map.Entry<Long, List<Long>> e : inboundAdmirers.entrySet()) {
            Long receiverB = e.getKey();
            List<Long> admirers = new ArrayList<>(e.getValue());
            Collections.shuffle(admirers, attRng);
            for (Long senderA : admirers.subList(0, Math.min(attentionCap, admirers.size()))) {
                if (Boolean.TRUE.equals(trueLikes.get(HardFilterContext.directedPairKey(receiverB, senderA)))) {
                    realizedMatches++;
                }
            }
        }

        double gini = MatchingMetricsService.computeGiniCoefficient(exposure.values());
        double cov = MatchingMetricsService.computeCatalogCoverage(exposure.values());
        long zeroExp = exposure.values().stream().filter(v -> v == 0).count();
        double zeroRate = snaps.isEmpty() ? 0.0 : (double) zeroExp / snaps.size();
        int maxExp = exposure.values().stream().mapToInt(Integer::intValue).max().orElse(0);

        return new RunMetrics(
                viewersWithPicks > 0 ? (double) hits / viewersWithPicks : 0.0,
                viewersWithPicks > 0 ? ndcgSum / viewersWithPicks : 0.0,
                totalPicks > 0 ? (double) rawMutual / totalPicks : 0.0,
                totalPicks > 0 ? (double) realizedMatches / totalPicks : 0.0,
                gini, cov, zeroRate, maxExp,
                divCnt > 0 ? divSum / divCnt : 0.0
        );
    }

    private static double computeIdealDcg(int k) {
        double idcg = 0.0;
        for (int r = 0; r < k; r++) {
            idcg += 2.0 / (Math.log(r + 2) / Math.log(2));
        }
        return idcg;
    }

    private Map<Long, List<Long>> runRandom(Map<Long, UserMatchingSnapshot> pop, HardFilterService hf, HardFilterContext hCtx, int k, Random rng) {
        Map<Long, List<Long>> out = new LinkedHashMap<>();
        for (UserMatchingSnapshot v : pop.values()) {
            List<UserMatchingSnapshot> elig = new ArrayList<>(hf.filterCandidatesForDaily(v, pop.values(), hCtx));
            Collections.shuffle(elig, rng);
            out.put(v.getUserId(), elig.subList(0, Math.min(k, elig.size())).stream().map(UserMatchingSnapshot::getUserId).toList());
        }
        return out;
    }

    private Map<Long, List<Long>> runMostPopular(Map<Long, UserMatchingSnapshot> pop, HardFilterService hf, HardFilterContext hCtx, Map<Long, Integer> popularity, int k) {
        Map<Long, List<Long>> out = new LinkedHashMap<>();
        for (UserMatchingSnapshot v : pop.values()) {
            List<UserMatchingSnapshot> elig = new ArrayList<>(hf.filterCandidatesForDaily(v, pop.values(), hCtx));
            elig.sort(Comparator.comparingInt((UserMatchingSnapshot c) -> popularity.getOrDefault(c.getUserId(), 0)).reversed()
                    .thenComparing(UserMatchingSnapshot::getUserId));
            out.put(v.getUserId(), elig.subList(0, Math.min(k, elig.size())).stream().map(UserMatchingSnapshot::getUserId).toList());
        }
        return out;
    }

    private Map<Long, List<Long>> runUncappedScore(Map<Long, UserMatchingSnapshot> pop, HardFilterService hf, HardFilterContext hCtx, ScoringContext sCtx, ScoringService scorer, int k) {
        Map<Long, List<Long>> out = new LinkedHashMap<>();
        for (UserMatchingSnapshot v : pop.values()) {
            List<UserMatchingSnapshot> elig = hf.filterCandidatesForDaily(v, pop.values(), hCtx);
            List<CompatibilityScoreResult> scored = new ArrayList<>(elig.size());
            for (UserMatchingSnapshot c : elig) scored.add(scorer.scorePair(v, c, sCtx));
            scored.sort(Comparator.comparingDouble(CompatibilityScoreResult::scoreS).reversed().thenComparing(CompatibilityScoreResult::userBId));
            out.put(v.getUserId(), scored.subList(0, Math.min(k, scored.size())).stream().map(CompatibilityScoreResult::userBId).toList());
        }
        return out;
    }

    private Map<Long, List<Long>> toIdMap(Map<Long, List<CandidateAllocation>> batch) {
        Map<Long, List<Long>> m = new LinkedHashMap<>();
        batch.forEach((k, v) -> m.put(k, v.stream().map(a -> a.candidate().getUserId()).toList()));
        return m;
    }

    // ==================== MÔ PHỎNG LIVE CONNECT 30 SEEDS ====================

    private record LiveConnectSimMetrics(double p50WaitS, double p95WaitS, double acceptRate, double timeoutRate, double substantiveRate) {}

    private LiveConnectSimMetrics simulateLiveConnectQueue(
            int numUsers, double theta0, double thetaMin, double gamma, double beta, long seed
    ) {
        Random rng = new Random(seed);
        MatchingProperties props = new MatchingProperties();
        props.getConnect().setTheta0(theta0);
        props.getConnect().setThetaMin(thetaMin);
        props.getConnect().setGammaPerSecond(gamma);
        props.getConnect().setBetaStarvation(beta);
        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
        HardFilterService hf = new HardFilterService(props);

        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 10, 0);
        // Mọi người dùng trong hàng đợi Live Connect đều đang trực tuyến (online=true)
        Map<Long, AgentTruth> agents = generateAgents(numUsers, 0.50, false, false, false, true, now, rng);
        Map<Long, UserMatchingSnapshot> snaps = new LinkedHashMap<>();
        agents.forEach((k, v) -> snaps.put(k, v.snap));
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(snaps.values()), Map.of(), now);
        Map<String, LocalDateTime> recentConnect = new HashMap<>();
        HardFilterContext hCtx = new HardFilterContext(numUsers, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), recentConnect, now);

        // Mô phỏng sự kiện rời rạc với bước thời gian 2s trong 120s
        Map<Long, Double> waitSeconds = new LinkedHashMap<>();
        for (long uid = 1; uid <= numUsers; uid++) waitSeconds.put(uid, (double) rng.nextInt(12));

        List<Double> matchedWaits = new ArrayList<>();
        int totalProposals = 0, acceptedBoth = 0, substantive = 0;
        Set<Long> finished = new HashSet<>();

        for (int t = 0; t <= 120; t += 2) {
            List<Long> q = new ArrayList<>();
            for (long uid = 1; uid <= numUsers; uid++) {
                if (!finished.contains(uid)) q.add(uid);
            }
            if (q.size() < 2) break;

            record Edge(Long a, Long b, double w, double s) {}
            List<Edge> edges = new ArrayList<>();
            for (int i = 0; i < q.size(); i++) {
                for (int j = i + 1; j < q.size(); j++) {
                    Long a = q.get(i), b = q.get(j);
                    if (!hf.passesLiveConnectFilter(snaps.get(a), snaps.get(b), hCtx)) continue;
                    double s = scorer.scorePair(snaps.get(a), snaps.get(b), sCtx).scoreS();
                    double avgW = (waitSeconds.get(a) + waitSeconds.get(b)) / 2.0;
                    double theta = Math.max(thetaMin, theta0 - gamma * avgW);
                    if (s >= theta) {
                        double weight = s + beta * Math.min(2.0, (waitSeconds.get(a) + waitSeconds.get(b)) / 120.0);
                        edges.add(new Edge(a, b, weight, s));
                    }
                }
            }
            edges.sort(Comparator.comparingDouble(Edge::w).reversed());
            Set<Long> usedThisTick = new HashSet<>();
            for (Edge e : edges) {
                if (usedThisTick.contains(e.a) || usedThisTick.contains(e.b)) continue;
                usedThisTick.add(e.a);
                usedThisTick.add(e.b);
                totalProposals++;
                double pA = trueLikeProbability(agents.get(e.a), agents.get(e.b), ext, sCtx);
                double pB = trueLikeProbability(agents.get(e.b), agents.get(e.a), ext, sCtx);
                boolean both = (rng.nextDouble() < Math.min(0.95, pA + 0.35)) && (rng.nextDouble() < Math.min(0.95, pB + 0.35));
                if (both) {
                    acceptedBoth++;
                    matchedWaits.add(waitSeconds.get(e.a));
                    matchedWaits.add(waitSeconds.get(e.b));
                    finished.add(e.a);
                    finished.add(e.b);
                    if (rng.nextDouble() < Math.min(0.92, 0.35 + e.s * 0.65)) {
                        substantive++;
                    }
                } else {
                    // Nếu 1 trong 2 từ chối/hết hạn, áp dụng thời gian nghỉ 24h giữa cặp này
                    recentConnect.put(HardFilterContext.symmetricPairKey(e.a, e.b), now);
                }
            }
            for (Long uid : q) {
                if (!finished.contains(uid)) {
                    waitSeconds.merge(uid, 2.0, Double::sum);
                }
            }
        }

        int timedOutUsers = numUsers - finished.size();
        for (int i = 0; i < timedOutUsers; i++) matchedWaits.add(120.0);

        double p50 = percentile(matchedWaits, 50.0);
        double p95 = percentile(matchedWaits, 95.0);
        double accRate = totalProposals > 0 ? (double) acceptedBoth / totalProposals : 0.0;
        double failRate = (double) timedOutUsers / numUsers;
        double subRate = acceptedBoth > 0 ? (double) substantive / acceptedBoth : 0.0;
        return new LiveConnectSimMetrics(p50, p95, accRate, failRate, subRate);
    }

    // ==================== SENSITIVITY & FEATURE ABLATION ====================

    private RunMetrics runSensitivityDaily(double mmrLambda, double temp, int cap, long seed) {
        Random rng = new Random(seed);
        MatchingProperties props = new MatchingProperties();
        props.getDaily().setMmrLambda(mmrLambda);
        props.getDaily().setExplorationTemperature(temp);
        props.getDaily().setDailyExposureCap(cap);

        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
        HardFilterService hf = new HardFilterService(props);
        GreedyCappedMmrDailyPickAllocator alloc = new GreedyCappedMmrDailyPickAllocator(hf, scorer, ext, props);

        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 10, 0);
        Map<Long, AgentTruth> agents = generateAgents(100, 0.50, false, false, false, now, rng);
        Map<Long, UserMatchingSnapshot> snaps = new LinkedHashMap<>();
        agents.forEach((k, v) -> snaps.put(k, v.snap));
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(snaps.values()), buildInitialHistory(agents, rng), now);
        HardFilterContext hCtx = new HardFilterContext(100, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        Map<String, Boolean> trueLikes = new HashMap<>();
        for (AgentTruth a : agents.values()) {
            for (AgentTruth b : agents.values()) {
                if (!a.snap.getUserId().equals(b.snap.getUserId())) {
                    trueLikes.put(HardFilterContext.directedPairKey(a.snap.getUserId(), b.snap.getUserId()),
                            rng.nextDouble() < trueLikeProbability(a, b, ext, sCtx));
                }
            }
        }
        Map<Long, List<Long>> res = toIdMap(alloc.allocateDailyBatch(snaps, hCtx, sCtx, Map.of(), seed + 17));
        return computeMetrics(res, snaps, ext, sCtx, trueLikes, 8);
    }

    private String runFeatureAblationStudy(int seedsCount, long baseSeed) {
        String[] droppedNames = {"NONE_FULL_MODEL", "DROP_interests", "DROP_questionnaire", "DROP_relationshipGoal",
                "DROP_learnedAffinity", "DROP_activity", "DROP_responseRate", "DROP_profileCompletion"};
        StringBuilder sb = new StringBuilder();
        sb.append("variant,meanHitAt5,meanNdcgAt5,meanRealizedMatch\n");

        for (int variantIdx = 0; variantIdx < droppedNames.length; variantIdx++) {
            List<Double> hits = new ArrayList<>(), ndcgs = new ArrayList<>(), reals = new ArrayList<>();
            for (int s = 0; s < seedsCount; s++) {
                long seed = baseSeed + s;
                MatchingProperties props = new MatchingProperties();
                if (variantIdx == 1) props.getWeights().setInterests(0.0);
                else if (variantIdx == 2) props.getWeights().setQuestionnaire(0.0);
                else if (variantIdx == 3) props.getWeights().setRelationshipGoal(0.0);
                else if (variantIdx == 4) props.getWeights().setLearnedAffinity(0.0);
                else if (variantIdx == 5) props.getWeights().setActivity(0.0);
                else if (variantIdx == 6) props.getWeights().setResponseRate(0.0);
                else if (variantIdx == 7) props.getWeights().setProfileCompletion(0.0);

                Random rng = new Random(seed);
                FeatureExtractor ext = new FeatureExtractor(props);
                PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
                HardFilterService hf = new HardFilterService(props);
                GreedyCappedMmrDailyPickAllocator alloc = new GreedyCappedMmrDailyPickAllocator(hf, scorer, ext, props);
                LocalDateTime now = LocalDateTime.of(2026, 11, 26, 10, 0);

                Map<Long, AgentTruth> agents = generateAgents(80, 0.50, false, false, false, now, rng);
                Map<Long, UserMatchingSnapshot> snaps = new LinkedHashMap<>();
                agents.forEach((k, v) -> snaps.put(k, v.snap));
                ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(snaps.values()), buildInitialHistory(agents, rng), now);
                HardFilterContext hCtx = new HardFilterContext(80, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

                Map<String, Boolean> trueLikes = new HashMap<>();
                for (AgentTruth a : agents.values()) {
                    for (AgentTruth b : agents.values()) {
                        if (!a.snap.getUserId().equals(b.snap.getUserId())) {
                            trueLikes.put(HardFilterContext.directedPairKey(a.snap.getUserId(), b.snap.getUserId()),
                                    rng.nextDouble() < trueLikeProbability(a, b, ext, sCtx));
                        }
                    }
                }
                RunMetrics m = computeMetrics(toIdMap(alloc.allocateDailyBatch(snaps, hCtx, sCtx, Map.of(), seed + 9)),
                        snaps, ext, sCtx, trueLikes, 8);
                hits.add(m.hitAt5);
                ndcgs.add(m.ndcgAt5);
                reals.add(m.realizedMutualMatchRate);
            }
            sb.append(String.format(Locale.US, "%s,%.4f,%.4f,%.4f%n",
                    droppedNames[variantIdx], mean(hits), mean(ndcgs), mean(reals)));
        }
        return sb.toString();
    }

    // ==================== SPEED DATING ARFF OFFLINE EVALUATION (ZERO LEAKAGE BY WAVE SPLIT) ====================

    private record SdRow(
            int wave, String viewerKey, String partnerKey,
            double[] preDateFeatures7, int decision, int match
    ) {}

    private String evaluateOfflineSpeedDatingDataset(Path arffPath) throws Exception {
        List<SdRow> rows = new ArrayList<>();
        boolean inData = false;
        try (BufferedReader br = Files.newBufferedReader(arffPath, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("%")) continue;
                if (!inData) {
                    if (line.equalsIgnoreCase("@data")) inData = true;
                    continue;
                }
                List<String> cols = parseArffCsvLine(line);
                if (cols.size() < 123) continue;

                Integer wave = parseIntNullable(cols.get(1));
                String gender = cols.get(2);
                Double age = parseDoubleNullable(cols.get(3));
                Double ageO = parseDoubleNullable(cols.get(4));
                Double intCorr = parseDoubleNullable(cols.get(107));
                Double expMatches = parseDoubleNullable(cols.get(111));
                Double prefShared = parseDoubleNullable(cols.get(20));
                Double impShared = parseDoubleNullable(cols.get(44));
                Double impSincere = parseDoubleNullable(cols.get(40));
                Double prefSincereO = parseDoubleNullable(cols.get(16));
                Integer dec = parseIntNullable(cols.get(120));
                Integer match = parseIntNullable(cols.get(122));
                if (wave == null || age == null || ageO == null || dec == null || match == null) continue;

                // Lấy đặc trưng TRƯỚC BUỔI HẸN (0 sử dụng đánh giá trong/sau buổi hẹn như like/decision_o/attractive_partner!)
                // Mapping gần đúng vào 7 chiều chuẩn hóa [0..1] của hệ thống Matching:
                // f0 interests: từ interests_correlate [-1,1] -> [0,1]
                double fInterests = intCorr != null ? FeatureExtractor.clamp01((intCorr + 1.0) / 2.0) : 0.5;
                // f1 questionnaire: tương đồng độ tuổi & trọng số coi trọng sự chân thành/cùng sở thích trước buổi hẹn
                double ageSim = FeatureExtractor.clamp01(1.0 - Math.abs(age - ageO) / 16.0);
                double valAlign = (impSincere != null && prefSincereO != null)
                        ? FeatureExtractor.clamp01(1.0 - Math.abs(impSincere - prefSincereO) / 100.0)
                        : 0.5;
                double fQuest = FeatureExtractor.clamp01(0.5 * ageSim + 0.5 * valAlign);
                // f2 goal alignment proxy: mức độ mong đợi gặp lại / cùng sở thích giữa hai bên
                double fGoal = (prefShared != null && impShared != null)
                        ? FeatureExtractor.clamp01(1.0 - Math.abs(prefShared - impShared) / 50.0) : 0.5;
                // f3 learnedAffinity proxy (pre-date expectation alignment), f4 activity (tham gia event=1.0), f5/f6 neutral/demographics
                double fAffinity = 0.0;
                double fActivity = 1.0;
                double fResponse = expMatches != null ? FeatureExtractor.clamp01(expMatches / 10.0) : 0.5;
                double fCompletion = 0.85;

                // Khóa người xem xấp xỉ từ tập thuộc tính tĩnh duy nhất (wave + gender + age + sở thích sports..yoga)
                StringBuilder sig = new StringBuilder();
                sig.append(wave).append("_").append(gender).append("_").append(age.intValue());
                for (int c = 73; c <= 89; c++) sig.append("_").append(cols.get(c));
                String partnerSig = wave + "_opp_" + ageO.intValue() + "_" + prefShared + "_" + prefSincereO;

                rows.add(new SdRow(wave, sig.toString(), partnerSig,
                        new double[]{fInterests, fQuest, fGoal, fAffinity, fActivity, fResponse, fCompletion}, dec, match));
            }
        }

        // Chia tách NGHIÊM NGẶT theo Wave (Thời gian / Đợt hoàn toàn độc lập): Waves 1..14 Train, Waves 15..21 Holdout Test
        List<LabeledImpressionSample> trainSamples = new ArrayList<>();
        Map<String, List<SdRow>> testSlatesByViewer = new LinkedHashMap<>();

        for (SdRow r : rows) {
            if (r.wave <= 14) {
                trainSamples.add(new LabeledImpressionSample(r.preDateFeatures7, r.match));
            } else {
                testSlatesByViewer.computeIfAbsent(r.viewerKey, k -> new ArrayList<>()).add(r);
            }
        }

        MatchingProperties props = new MatchingProperties();
        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer priorScorer = new PriorWeightsScorer(ext, props);
        LogisticScorer logScorer = new LogisticScorer(ext, props);

        List<LabeledImpressionSample> testSamples = new ArrayList<>();
        testSlatesByViewer.values().forEach(l -> l.forEach(r -> testSamples.add(new LabeledImpressionSample(r.preDateFeatures7, r.match))));
        TrainingEvaluationReport rep = logScorer.trainAndEvaluateHoldout(trainSamples, testSamples, trainSamples.size() + testSamples.size());

        // Đánh giá 4 chiến lược xếp hạng trên từng slate người tham gia trong Waves 15..21 (K=5, giữ viewer có >= 5 partner)
        Random rng = new Random(2026L);
        int evalUsers = 0, randHits = 0, priorHits = 0, logHits = 0;
        double randNdcg = 0, priorNdcg = 0, logNdcg = 0;
        List<Double> randScores = new ArrayList<>(), priorScores = new ArrayList<>(), logScores = new ArrayList<>();
        List<Integer> labels = new ArrayList<>();

        for (List<SdRow> slate : testSlatesByViewer.values()) {
            if (slate.size() < 5) continue;
            evalUsers++;

            List<SdRow> sRand = new ArrayList<>(slate);
            Collections.shuffle(sRand, rng);
            randHits += hitInTopK(sRand, 5);
            randNdcg += ndcgBinary(sRand, 5);

            List<SdRow> sPrior = new ArrayList<>(slate);
            sPrior.sort(Comparator.comparingDouble((SdRow x) -> logScorer.scorePriorRawVector(x.preDateFeatures7)).reversed());
            priorHits += hitInTopK(sPrior, 5);
            priorNdcg += ndcgBinary(sPrior, 5);

            List<SdRow> sLog = new ArrayList<>(slate);
            sLog.sort(Comparator.comparingDouble((SdRow x) -> logScorer.predictRawVector(x.preDateFeatures7)).reversed());
            logHits += hitInTopK(sLog, 5);
            logNdcg += ndcgBinary(sLog, 5);

            for (SdRow x : slate) {
                randScores.add(rng.nextDouble());
                priorScores.add(logScorer.scorePriorRawVector(x.preDateFeatures7));
                logScores.add(logScorer.predictRawVector(x.preDateFeatures7));
                labels.add(x.match);
            }
        }

        double randAuc = LogisticScorer.computeRocAuc(randScores, labels);
        double priorAuc = LogisticScorer.computeRocAuc(priorScores, labels);
        double logAuc = LogisticScorer.computeRocAuc(logScores, labels);

        return String.format(Locale.US,
                "dataset,trainRows_W1_14,testRows_W15_21,testUsers_ge5,algorithm,rocAuc,hitAt5,ndcgAt5,notes%n"
                        + "SpeedDating_OpenML40536,%d,%d,%d,Random,%.4f,%.4f,%.4f,Pre-date baseline%n"
                        + "SpeedDating_OpenML40536,%d,%d,%d,PriorWeightsScorer,%.4f,%.4f,%.4f,Zero training on SpeedDating%n"
                        + "SpeedDating_OpenML40536,%d,%d,%d,LogisticScorer_WaveSplit,%.4f,%.4f,%.4f,Trained Waves 1..14 / Tested Waves 15..21 (activated=%s)%n",
                trainSamples.size(), testSamples.size(), evalUsers,
                randAuc, (double) randHits / Math.max(1, evalUsers), randNdcg / Math.max(1, evalUsers),
                trainSamples.size(), testSamples.size(), evalUsers,
                priorAuc, (double) priorHits / Math.max(1, evalUsers), priorNdcg / Math.max(1, evalUsers),
                trainSamples.size(), testSamples.size(), evalUsers,
                logAuc, (double) logHits / Math.max(1, evalUsers), logNdcg / Math.max(1, evalUsers), rep.activated());
    }

    private static int hitInTopK(List<SdRow> slate, int k) {
        for (int i = 0; i < Math.min(k, slate.size()); i++) {
            if (slate.get(i).match == 1) return 1;
        }
        return 0;
    }

    private static double ndcgBinary(List<SdRow> slate, int k) {
        double dcg = 0.0;
        int positives = 0;
        for (SdRow r : slate) if (r.match == 1) positives++;
        if (positives == 0) return 0.0;
        for (int i = 0; i < Math.min(k, slate.size()); i++) {
            if (slate.get(i).match == 1) dcg += 1.0 / (Math.log(i + 2) / Math.log(2));
        }
        double idcg = 0.0;
        for (int i = 0; i < Math.min(k, positives); i++) {
            idcg += 1.0 / (Math.log(i + 2) / Math.log(2));
        }
        return idcg > 0 ? dcg / idcg : 0.0;
    }

    private static List<String> parseArffCsvLine(String line) {
        List<String> out = new ArrayList<>(130);
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        char quoteChar = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == quoteChar) inQuotes = false;
                else cur.append(c);
            } else if (c == '\'' || c == '"') {
                inQuotes = true;
                quoteChar = c;
            } else if (c == ',') {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString().trim());
        return out;
    }

    private static Integer parseIntNullable(String s) {
        if (s == null || s.isEmpty() || "?".equals(s)) return null;
        try { return Integer.parseInt(s); } catch (Exception e) { return null; }
    }

    private static Double parseDoubleNullable(String s) {
        if (s == null || s.isEmpty() || "?".equals(s)) return null;
        try { return Double.parseDouble(s); } catch (Exception e) { return null; }
    }

    private static double[] toFeatureVec(Map<String, Double> f) {
        double[] v = new double[LogisticScorer.FEATURE_ORDER.size()];
        for (int i = 0; i < LogisticScorer.FEATURE_ORDER.size(); i++) {
            v[i] = f.getOrDefault(LogisticScorer.FEATURE_ORDER.get(i), 0.0);
        }
        return v;
    }

    // ==================== TOÁN THỐNG KÊ (BOOTSTRAP 95% CI & WILCOXON) ====================

    private void appendStatRow(StringBuilder sb, String label, String metric, List<Double> a, List<Double> b, long seed) {
        PairedStatResult r = computePairedStats(a, b, seed);
        sb.append(String.format(Locale.US, "%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.6f,%s%n",
                label, metric, r.meanA, r.sdA, r.meanB, r.sdB, r.meanDiff,
                r.ciLow95, r.ciHigh95, r.wilcoxonPValue, r.significantNotZero));
    }

    private PairedStatResult computePairedStats(List<Double> a, List<Double> b, long seed) {
        int n = Math.min(a.size(), b.size());
        double[] diffs = new double[n];
        for (int i = 0; i < n; i++) diffs[i] = a.get(i) - b.get(i);

        double mA = mean(a), sA = sd(a, mA);
        double mB = mean(b), sB = sd(b, mB);
        double mDiff = meanArr(diffs);

        // Paired Bootstrap 95% CI (2.000 mẫu lặp lại)
        int B = 2000;
        double[] bootMeans = new double[B];
        Random rng = new Random(seed);
        for (int r = 0; r < B; r++) {
            double sum = 0.0;
            for (int i = 0; i < n; i++) sum += diffs[rng.nextInt(n)];
            bootMeans[r] = sum / n;
        }
        Arrays.sort(bootMeans);
        double ciLow = bootMeans[(int) Math.floor(0.025 * B)];
        double ciHigh = bootMeans[(int) Math.floor(0.975 * B)];
        boolean sig = (ciLow > 0.0 && ciHigh > 0.0) || (ciLow < 0.0 && ciHigh < 0.0);

        double wilcoxonP = wilcoxonSignedRankTwoTailedP(diffs);
        return new PairedStatResult(mA, sA, mB, sB, mDiff, ciLow, ciHigh, wilcoxonP, sig);
    }

    private static double wilcoxonSignedRankTwoTailedP(double[] diffs) {
        List<Double> nonZero = new ArrayList<>();
        for (double d : diffs) if (Math.abs(d) > 1e-9) nonZero.add(d);
        int m = nonZero.size();
        if (m == 0) return 1.0;

        nonZero.sort(Comparator.comparingDouble(Math::abs));
        double wPlus = 0.0, wMinus = 0.0;
        int i = 0;
        while (i < m) {
            int j = i;
            double absVal = Math.abs(nonZero.get(i));
            while (j < m && Math.abs(Math.abs(nonZero.get(j)) - absVal) <= 1e-12) j++;
            double avgRank = (i + 1 + j) / 2.0;
            for (int k = i; k < j; k++) {
                if (nonZero.get(k) > 0) wPlus += avgRank;
                else wMinus += avgRank;
            }
            i = j;
        }
        double w = Math.min(wPlus, wMinus);
        double meanW = m * (m + 1.0) / 4.0;
        double sdW = Math.sqrt(m * (m + 1.0) * (2.0 * m + 1.0) / 24.0);
        if (sdW <= 1e-12) return 1.0;
        double z = Math.abs(w - meanW) / sdW;
        return Math.min(1.0, 2.0 * (1.0 - normalCdf(z)));
    }

    private static double normalCdf(double z) {
        return 0.5 * (1.0 + erf(z / Math.sqrt(2.0)));
    }

    private static double erf(double x) {
        double t = 1.0 / (1.0 + 0.3275911 * Math.abs(x));
        double y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }

    private void appendAvgScenario(StringBuilder sb, String scenario, int n, double ratio, String algo, List<RunMetrics> ms) {
        sb.append(String.format(Locale.US, "%s,%d,%.2f,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%d%n",
                scenario, n, ratio, algo,
                mean(ms.stream().map(RunMetrics::hitAt5).toList()),
                mean(ms.stream().map(RunMetrics::ndcgAt5).toList()),
                mean(ms.stream().map(RunMetrics::realizedMutualMatchRate).toList()),
                mean(ms.stream().map(RunMetrics::gini).toList()),
                mean(ms.stream().map(RunMetrics::coverage).toList()),
                mean(ms.stream().map(RunMetrics::zeroExposureRate).toList()),
                ms.stream().mapToInt(RunMetrics::maxExposure).max().orElse(0)));
    }

    private static double mean(List<Double> v) { return v.isEmpty() ? 0.0 : v.stream().mapToDouble(Double::doubleValue).average().orElse(0.0); }
    private static double meanArr(double[] v) { double s = 0; for (double x : v) s += x; return v.length > 0 ? s / v.length : 0; }
    private static double sd(List<Double> v, double m) {
        if (v.size() <= 1) return 0.0;
        double s = 0;
        for (double x : v) s += (x - m) * (x - m);
        return Math.sqrt(s / (v.size() - 1));
    }
    private static double percentile(List<Double> vals, double p) {
        if (vals.isEmpty()) return 0.0;
        List<Double> c = new ArrayList<>(vals);
        Collections.sort(c);
        int idx = Math.max(0, Math.min(c.size() - 1, (int) Math.ceil((p / 100.0) * c.size()) - 1));
        return c.get(idx);
    }
}
