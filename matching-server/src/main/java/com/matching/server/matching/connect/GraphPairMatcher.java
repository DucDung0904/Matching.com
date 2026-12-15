package com.matching.server.matching.connect;

import com.matching.server.matching.model.CompatibilityScoreResult;

import java.util.List;

/**
 * Giao diện thuật toán ghép cặp trọng số lớn nhất trên đồ thị chung Q (Pluggable Graph Pair Matcher - Đặc tả Mục D):
 * - Bản hiện tại: GreedyMaxWeightPairMatcher (Tham lam theo trọng số cạnh giảm dần, đảm bảo các cạnh rời nhau).
 * - Có thể thay thế bằng EdmondsBlossomPairMatcher (Maximum Weight General Graph Matching) mà không đổi LiveConnectEngine.
 */
public interface GraphPairMatcher {

    record WeightedCandidateEdge(
            Long userAId,
            Long userBId,
            double rawScoreS,
            double dynamicThreshold,
            double edgeWeight,
            CompatibilityScoreResult scoreResult
    ) {}

    /**
     * Tìm tập các cặp ghép đôi rời nhau (disjoint edges) tối đa hóa tổng trọng số cạnh.
     * Đảm bảo tuyệt đối một đỉnh (userId) chỉ xuất hiện trong tối đa 1 cạnh được chọn.
     */
    List<WeightedCandidateEdge> findDisjointMatching(List<WeightedCandidateEdge> eligibleEdges);

    String getMatcherName();
}
