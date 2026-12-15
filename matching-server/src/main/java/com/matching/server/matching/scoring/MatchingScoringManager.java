package com.matching.server.matching.scoring;

import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Bộ điều phối chấm điểm chính (@Primary ScoringService):
 * - Mặc định dùng PriorWeightsScorer.
 * - Tự động chuyển sang LogisticScorer khi LogisticScorer đã đủ nhãn (>= 200) và có ROC-AUC ngoại tuyến vượt PriorWeightsScorer.
 */
@Service
@Primary
public class MatchingScoringManager implements ScoringService {

    private final PriorWeightsScorer priorWeightsScorer;
    private final LogisticScorer logisticScorer;

    public MatchingScoringManager(
            PriorWeightsScorer priorWeightsScorer,
            LogisticScorer logisticScorer
    ) {
        this.priorWeightsScorer = priorWeightsScorer;
        this.logisticScorer = logisticScorer;
    }

    public ScoringService activeDelegate() {
        return logisticScorer.isActivated() ? logisticScorer : priorWeightsScorer;
    }

    @Override
    public CompatibilityScoreResult scorePair(
            UserMatchingSnapshot userA,
            UserMatchingSnapshot userB,
            ScoringContext context
    ) {
        return activeDelegate().scorePair(userA, userB, context);
    }

    @Override
    public double scoreOneWay(
            UserMatchingSnapshot viewerA,
            UserMatchingSnapshot candidateB,
            ScoringContext context
    ) {
        return activeDelegate().scoreOneWay(viewerA, candidateB, context);
    }

    @Override
    public String getAlgoVersion() {
        return activeDelegate().getAlgoVersion();
    }

    public PriorWeightsScorer getPriorWeightsScorer() {
        return priorWeightsScorer;
    }

    public LogisticScorer getLogisticScorer() {
        return logisticScorer;
    }
}
