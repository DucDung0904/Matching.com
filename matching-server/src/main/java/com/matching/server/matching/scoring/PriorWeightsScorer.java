package com.matching.server.matching.scoring;

import com.matching.server.config.MatchingProperties;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.FeatureExtractor.DirectionalFeatures;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Bộ chấm điểm mặc định PriorWeightsScorer:
 * - Điểm một chiều: P(A->B) = Σ w'_i * f_i(A,B)
 * - Điểm hai chiều: S(A,B) = 2 * P(A->B) * P(B->A) / (P(A->B) + P(B->A)), bằng 0 nếu mẫu số bằng 0.
 */
@Component
public class PriorWeightsScorer implements ScoringService {

    private final FeatureExtractor featureExtractor;
    private final MatchingProperties properties;

    public PriorWeightsScorer(FeatureExtractor featureExtractor, MatchingProperties properties) {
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

        double pAB = computeLinearScore(dirAB.features(), dirAB.effectiveWeights());
        double pBA = computeLinearScore(dirBA.features(), dirBA.effectiveWeights());
        double sAB = computeHarmonicMean(pAB, pBA);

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
        return FeatureExtractor.round4(computeLinearScore(dirAB.features(), dirAB.effectiveWeights()));
    }

    public static double computeLinearScore(Map<String, Double> features, Map<String, Double> weights) {
        double sum = 0.0;
        for (Map.Entry<String, Double> e : features.entrySet()) {
            double w = weights.getOrDefault(e.getKey(), 0.0);
            sum += w * e.getValue();
        }
        return FeatureExtractor.clamp01(sum);
    }

    public static double computeHarmonicMean(double pAToB, double pBToA) {
        double a = Math.max(0.0, pAToB);
        double b = Math.max(0.0, pBToA);
        double denom = a + b;
        if (denom <= 1e-12) {
            return 0.0;
        }
        return FeatureExtractor.clamp01((2.0 * a * b) / denom);
    }

    @Override
    public String getAlgoVersion() {
        return properties.getAlgoVersion();
    }
}
