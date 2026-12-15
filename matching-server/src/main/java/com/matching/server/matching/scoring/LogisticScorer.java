package com.matching.server.matching.scoring;

import com.matching.server.config.MatchingProperties;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.FeatureExtractor.DirectionalFeatures;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Bộ chấm điểm LogisticScorer:
 *   P(A->B) = σ(β_0 + Σ β_i * f_i(A,B))
 * với σ(z) = 1 / (1 + e^(-z)).
 *
 * Quy tắc kích hoạt theo Đặc tả Mục B:
 * - Chỉ bật khi số lượt có nhãn >= logisticMinLabeledImpressions (mặc định 200)
 * - Đánh giá ngoại tuyến trên tập kiểm định tách riêng (Holdout Validation 20% hoặc tập test độc lập)
 * - Chỉ bật khi Holdout ROC-AUC vượt PriorWeightsScorer tối thiểu logisticMinAucImprovement.
 */
@Component
public class LogisticScorer implements ScoringService {

    public static final List<String> FEATURE_ORDER = List.of(
            FeatureExtractor.FEAT_INTERESTS,
            FeatureExtractor.FEAT_QUESTIONNAIRE,
            FeatureExtractor.FEAT_RELATIONSHIP_GOAL,
            FeatureExtractor.FEAT_LEARNED_AFFINITY,
            FeatureExtractor.FEAT_ACTIVITY,
            FeatureExtractor.FEAT_RESPONSE_RATE,
            FeatureExtractor.FEAT_PROFILE_COMPLETION
    );

    public record LabeledImpressionSample(
            double[] featureVector,
            int label // 1 = LIKE / ACCEPT / CONTINUE_FRIEND, 0 = SKIP / DECLINE / EARLY_END / REPORT
    ) {}

    public record TrainingEvaluationReport(
            int totalSamples,
            int trainSamplesCount,
            int holdoutSamplesCount,
            double logisticRocAuc,
            double priorRocAuc,
            boolean activated,
            double interceptBeta0,
            Map<String, Double> coefficientsByFeature,
            String reason
    ) {}

    public record HitAtKComparisonReport(
            int evaluatedUsersCount,
            int k,
            double logisticHitAtK,
            double priorHitAtK,
            double randomHitAtK
    ) {}

    private final FeatureExtractor featureExtractor;
    private final MatchingProperties properties;

    private volatile boolean activated = false;
    private volatile double beta0 = -1.20;
    private volatile double[] betas = new double[]{1.80, 1.20, 0.90, 0.90, 0.60, 0.30, 0.30};
    private volatile double lastLogisticAuc = 0.0;
    private volatile double lastPriorAuc = 0.0;
    private volatile int lastTrainedSampleCount = 0;

    public LogisticScorer(FeatureExtractor featureExtractor, MatchingProperties properties) {
        this.featureExtractor = featureExtractor;
        this.properties = properties;
    }

    @Override
    public CompatibilityScoreResult scorePair(
            UserMatchingSnapshot userA,
            UserMatchingSnapshot userB,
            ScoringContext context
    ) {
        DirectionalFeatures dirAB = featureExtractor.extractDirectional(userA, userB, context);
        DirectionalFeatures dirBA = featureExtractor.extractDirectional(userB, userA, context);

        double pAB = computeLogisticProbability(dirAB.features());
        double pBA = computeLogisticProbability(dirBA.features());
        double sAB = PriorWeightsScorer.computeHarmonicMean(pAB, pBA);

        return new CompatibilityScoreResult(
                userA.getUserId(),
                userB.getUserId(),
                FeatureExtractor.round4(sAB),
                FeatureExtractor.round4(pAB),
                FeatureExtractor.round4(pBA),
                dirAB.features(),
                dirBA.features(),
                dirAB.effectiveWeights(),
                dirBA.effectiveWeights(),
                dirAB.sharedInterestCodes(),
                dirAB.sharedInterestNamesVi(),
                dirAB.reasons(),
                dirBA.reasons(),
                getAlgoVersion()
        );
    }

    @Override
    public double scoreOneWay(
            UserMatchingSnapshot viewerA,
            UserMatchingSnapshot candidateB,
            ScoringContext context
    ) {
        DirectionalFeatures dirAB = featureExtractor.extractDirectional(viewerA, candidateB, context);
        return FeatureExtractor.round4(computeLogisticProbability(dirAB.features()));
    }

    public double computeLogisticProbability(Map<String, Double> features) {
        double z = beta0;
        double[] currentBetas = this.betas;
        for (int i = 0; i < FEATURE_ORDER.size() && i < currentBetas.length; i++) {
            double fVal = features.getOrDefault(FEATURE_ORDER.get(i), 0.0);
            z += currentBetas[i] * fVal;
        }
        return sigmoid(z);
    }

    public double predictRawVector(double[] featureVector) {
        double z = beta0;
        double[] currentBetas = this.betas;
        for (int j = 0; j < currentBetas.length && j < featureVector.length; j++) {
            z += currentBetas[j] * featureVector[j];
        }
        return sigmoid(z);
    }

    public double scorePriorRawVector(double[] featureVector) {
        double[] priorWeights = getPriorWeightsArray();
        double p = 0.0;
        for (int j = 0; j < priorWeights.length && j < featureVector.length; j++) {
            p += priorWeights[j] * featureVector[j];
        }
        return p;
    }

    public static double sigmoid(double z) {
        if (z >= 35.0) return 1.0;
        if (z <= -35.0) return 0.0;
        return 1.0 / (1.0 + Math.exp(-z));
    }

    /**
     * Chia tập mẫu có nhãn theo tỉ lệ 80% Train / 20% Holdout Validation (phân tầng theo nhãn để giữ cân bằng lớp),
     * huấn luyện Logistic Regression có điều chuẩn L2 và so sánh ROC-AUC ngoại tuyến trên tập Holdout.
     */
    public synchronized TrainingEvaluationReport trainAndEvaluate(List<LabeledImpressionSample> allSamples) {
        int n = allSamples != null ? allSamples.size() : 0;
        int minRequired = properties.getScoring().getLogisticMinLabeledImpressions();

        if (n < minRequired) {
            this.activated = false;
            this.lastTrainedSampleCount = n;
            return new TrainingEvaluationReport(
                    n, 0, 0, 0.0, 0.0, false, beta0, getCoefficientsMap(),
                    "Chưa đủ số mẫu có nhãn (" + n + "/" + minRequired + ") -> Giữ PriorWeightsScorer mặc định."
            );
        }

        List<LabeledImpressionSample> trainSplit = new ArrayList<>();
        List<LabeledImpressionSample> holdoutSplit = new ArrayList<>();
        int posIdx = 0;
        int negIdx = 0;
        for (LabeledImpressionSample s : allSamples) {
            if (s.label() == 1) {
                if ((posIdx++ % 5) == 4) holdoutSplit.add(s);
                else trainSplit.add(s);
            } else {
                if ((negIdx++ % 5) == 4) holdoutSplit.add(s);
                else trainSplit.add(s);
            }
        }
        if (holdoutSplit.isEmpty()) {
            holdoutSplit = allSamples;
        }
        return trainAndEvaluateHoldout(trainSplit, holdoutSplit, n);
    }

    /**
     * Huấn luyện trên tập trainSamples và đánh giá ROC-AUC độc lập trên tập holdoutSamples.
     */
    public synchronized TrainingEvaluationReport trainAndEvaluateHoldout(
            List<LabeledImpressionSample> trainSamples,
            List<LabeledImpressionSample> holdoutSamples,
            int totalAvailableLabeledCount
    ) {
        int minRequired = properties.getScoring().getLogisticMinLabeledImpressions();
        int dim = FEATURE_ORDER.size();
        int nTrain = trainSamples != null ? trainSamples.size() : 0;
        int nHoldout = holdoutSamples != null ? holdoutSamples.size() : 0;

        if (totalAvailableLabeledCount < minRequired || nTrain == 0 || nHoldout == 0) {
            this.activated = false;
            this.lastTrainedSampleCount = totalAvailableLabeledCount;
            return new TrainingEvaluationReport(
                    totalAvailableLabeledCount, nTrain, nHoldout, 0.0, 0.0, false, beta0, getCoefficientsMap(),
                    "Chưa đủ số mẫu có nhãn (" + totalAvailableLabeledCount + "/" + minRequired + ") -> Giữ PriorWeightsScorer mặc định."
            );
        }

        double b0 = 0.0;
        double[] b = new double[dim];
        double v0 = 0.0;
        double[] v = new double[dim];
        double lr = 0.35;
        double momentum = 0.90;
        double l2 = 0.0005;
        int epochs = 1200;

        for (int ep = 0; ep < epochs; ep++) {
            double grad0 = 0.0;
            double[] grad = new double[dim];
            for (LabeledImpressionSample s : trainSamples) {
                double z = b0;
                for (int j = 0; j < dim; j++) {
                    z += b[j] * s.featureVector()[j];
                }
                double pred = sigmoid(z);
                double err = pred - s.label();
                grad0 += err;
                for (int j = 0; j < dim; j++) {
                    grad[j] += err * s.featureVector()[j];
                }
            }
            v0 = momentum * v0 + (grad0 / nTrain);
            b0 -= lr * v0;
            for (int j = 0; j < dim; j++) {
                v[j] = momentum * v[j] + ((grad[j] / nTrain) + l2 * b[j]);
                b[j] -= lr * v[j];
            }
        }

        double[] priorWeights = getPriorWeightsArray();
        List<Double> logisticPreds = new ArrayList<>(nHoldout);
        List<Double> priorPreds = new ArrayList<>(nHoldout);
        List<Integer> labels = new ArrayList<>(nHoldout);

        for (LabeledImpressionSample s : holdoutSamples) {
            double zLog = b0;
            double pPrior = 0.0;
            for (int j = 0; j < dim; j++) {
                zLog += b[j] * s.featureVector()[j];
                pPrior += priorWeights[j] * s.featureVector()[j];
            }
            logisticPreds.add(sigmoid(zLog));
            priorPreds.add(pPrior);
            labels.add(s.label());
        }

        double logAuc = computeRocAuc(logisticPreds, labels);
        double priAuc = computeRocAuc(priorPreds, labels);
        double minDiff = properties.getScoring().getLogisticMinAucImprovement();

        this.beta0 = FeatureExtractor.round4(b0);
        for (int j = 0; j < dim; j++) {
            b[j] = FeatureExtractor.round4(b[j]);
        }
        this.betas = b;
        this.lastLogisticAuc = FeatureExtractor.round4(logAuc);
        this.lastPriorAuc = FeatureExtractor.round4(priAuc);
        this.lastTrainedSampleCount = totalAvailableLabeledCount;

        if (logAuc >= priAuc + minDiff) {
            this.activated = true;
            return new TrainingEvaluationReport(
                    totalAvailableLabeledCount, nTrain, nHoldout, this.lastLogisticAuc, this.lastPriorAuc,
                    true, this.beta0, getCoefficientsMap(),
                    "Đã kích hoạt LogisticScorer (Holdout AUC=" + this.lastLogisticAuc + " > Prior AUC=" + this.lastPriorAuc + ")"
            );
        } else {
            this.activated = false;
            return new TrainingEvaluationReport(
                    totalAvailableLabeledCount, nTrain, nHoldout, this.lastLogisticAuc, this.lastPriorAuc,
                    false, this.beta0, getCoefficientsMap(),
                    "Holdout AUC của LogisticScorer (" + this.lastLogisticAuc + ") chưa vượt ngưỡng cải thiện so với PriorWeightsScorer (" + this.lastPriorAuc + ")"
            );
        }
    }

    /**
     * Đánh giá và so sánh trực tiếp chỉ số xếp hạng Hit@K trên tập danh sách ứng viên kiểm định (Holdout User Slates)
     * giữa LogisticScorer, PriorWeightsScorer và Ngẫu nhiên thuần túy.
     */
    public HitAtKComparisonReport evaluateHitAtKComparison(
            List<List<LabeledImpressionSample>> holdoutUserSlates,
            int k,
            long randomSeed
    ) {
        if (holdoutUserSlates == null || holdoutUserSlates.isEmpty() || k <= 0) {
            return new HitAtKComparisonReport(0, k, 0.0, 0.0, 0.0);
        }

        int logHits = 0;
        int priorHits = 0;
        int randomHits = 0;
        int validUsers = 0;
        Random rng = new Random(randomSeed);

        for (List<LabeledImpressionSample> slate : holdoutUserSlates) {
            if (slate == null || slate.isEmpty()) continue;
            validUsers++;

            List<LabeledImpressionSample> byLogistic = new ArrayList<>(slate);
            byLogistic.sort(Comparator.comparingDouble((LabeledImpressionSample s) -> predictRawVector(s.featureVector())).reversed());
            if (hasHitInTopK(byLogistic, k)) logHits++;

            List<LabeledImpressionSample> byPrior = new ArrayList<>(slate);
            byPrior.sort(Comparator.comparingDouble((LabeledImpressionSample s) -> scorePriorRawVector(s.featureVector())).reversed());
            if (hasHitInTopK(byPrior, k)) priorHits++;

            List<LabeledImpressionSample> byRandom = new ArrayList<>(slate);
            Collections.shuffle(byRandom, rng);
            if (hasHitInTopK(byRandom, k)) randomHits++;
        }

        if (validUsers == 0) {
            return new HitAtKComparisonReport(0, k, 0.0, 0.0, 0.0);
        }
        return new HitAtKComparisonReport(
                validUsers,
                k,
                FeatureExtractor.round4((double) logHits / validUsers),
                FeatureExtractor.round4((double) priorHits / validUsers),
                FeatureExtractor.round4((double) randomHits / validUsers)
        );
    }

    private static boolean hasHitInTopK(List<LabeledImpressionSample> rankedSlate, int k) {
        int limit = Math.min(k, rankedSlate.size());
        for (int i = 0; i < limit; i++) {
            if (rankedSlate.get(i).label() == 1) return true;
        }
        return false;
    }

    private double[] getPriorWeightsArray() {
        return new double[]{
                properties.getWeights().getInterests(),
                properties.getWeights().getQuestionnaire(),
                properties.getWeights().getRelationshipGoal(),
                properties.getWeights().getLearnedAffinity(),
                properties.getWeights().getActivity(),
                properties.getWeights().getResponseRate(),
                properties.getWeights().getProfileCompletion()
        };
    }

    /**
     * Tính chỉ số ROC-AUC bằng phương pháp Mann-Whitney U (Wilcoxon Rank-Sum).
     */
    public static double computeRocAuc(List<Double> scores, List<Integer> labels) {
        if (scores == null || labels == null || scores.size() != labels.size() || scores.isEmpty()) {
            return 0.5;
        }
        int posCount = 0;
        int negCount = 0;
        for (int y : labels) {
            if (y == 1) posCount++;
            else negCount++;
        }
        if (posCount == 0 || negCount == 0) return 0.5;

        double concordant = 0.0;
        for (int i = 0; i < scores.size(); i++) {
            if (labels.get(i) != 1) continue;
            double si = scores.get(i);
            for (int j = 0; j < scores.size(); j++) {
                if (labels.get(j) != 0) continue;
                double sj = scores.get(j);
                if (si > sj) concordant += 1.0;
                else if (Math.abs(si - sj) <= 1e-12) concordant += 0.5;
            }
        }
        return concordant / ((double) posCount * negCount);
    }

    public Map<String, Double> getCoefficientsMap() {
        Map<String, Double> map = new LinkedHashMap<>();
        double[] current = this.betas;
        for (int i = 0; i < FEATURE_ORDER.size() && i < current.length; i++) {
            map.put(FEATURE_ORDER.get(i), current[i]);
        }
        return map;
    }

    public boolean isActivated() { return activated; }
    public void setActivated(boolean activated) { this.activated = activated; }
    public double getBeta0() { return beta0; }
    public double getLastLogisticAuc() { return lastLogisticAuc; }
    public double getLastPriorAuc() { return lastPriorAuc; }
    public int getLastTrainedSampleCount() { return lastTrainedSampleCount; }

    @Override
    public String getAlgoVersion() {
        return "logistic-v1.0";
    }
}
