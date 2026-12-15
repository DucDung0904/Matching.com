package com.matching.server.matching.scoring;

import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;

/**
 * Giao diện chấm điểm tương thích có thể thay thế (Pluggable Scoring Strategy):
 * - (a) PriorWeightsScorer (mặc định: P(A->B) = Σ w_i * f_i(A,B))
 * - (b) LogisticScorer (P(A->B) = σ(β_0 + Σ β_i * f_i(A,B)) huấn luyện từ bảng impressions)
 * Cả hai tính năng (5 Gợi ý mỗi ngày & Kết nối trực tiếp) dùng CHUNG giao diện này.
 */
public interface ScoringService {

    /**
     * Chấm điểm tương thích hai chiều S(A,B) = 2*P(A->B)*P(B->A) / (P(A->B)+P(B->A)) kèm đầy đủ đặc trưng và lý do.
     */
    CompatibilityScoreResult scorePair(
            UserMatchingSnapshot userA,
            UserMatchingSnapshot userB,
            ScoringContext context
    );

    /**
     * Chấm điểm một chiều P(A->B) ∈ [0, 1].
     */
    double scoreOneWay(
            UserMatchingSnapshot viewerA,
            UserMatchingSnapshot candidateB,
            ScoringContext context
    );

    /**
     * Tên phiên bản thuật toán đang kích hoạt (lưu vào cột algo_version của impressions / daily_picks).
     */
    String getAlgoVersion();
}
