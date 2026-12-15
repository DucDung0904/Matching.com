package com.matching.server.matching.model;

import java.util.List;
import java.util.Map;

/**
 * Kết quả chấm điểm tương thích hai chiều S(A,B) đầy đủ khả năng giải thích (Explainable AI / Recommender):
 * - Điểm hai chiều S(A,B) = 2 * P(A->B) * P(B->A) / (P(A->B) + P(B->A))
 * - Điểm một chiều P(A->B) và P(B->A)
 * - Vector đặc trưng chuẩn hóa [0..1] và trọng số thực tế sau tự chuẩn hóa
 * - Danh sách lý do gợi ý có cấu trúc cho A và cho B
 * - Phiên bản thuật toán (algo_version)
 */
public record CompatibilityScoreResult(
        Long userAId,
        Long userBId,
        double scoreS,
        double pAToB,
        double pBToA,
        Map<String, Double> featuresAToB,
        Map<String, Double> featuresBToA,
        Map<String, Double> effectiveWeightsAToB,
        Map<String, Double> effectiveWeightsBToA,
        List<String> sharedInterestCodes,
        List<String> sharedInterestNamesVi,
        List<MatchReasonDto> reasonsForA,
        List<MatchReasonDto> reasonsForB,
        String algoVersion
) {
    public int scorePercent() {
        return (int) Math.round(Math.max(0.0, Math.min(1.0, scoreS)) * 100.0);
    }
}
