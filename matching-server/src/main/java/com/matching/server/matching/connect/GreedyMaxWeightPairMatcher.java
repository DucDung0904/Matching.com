package com.matching.server.matching.connect;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Thuật toán ghép cặp tham lam theo trọng số cạnh lớn nhất (Greedy Maximum-Weight Disjoint Matching):
 *   trọng_số(a,b) = S(a,b) + β * (chờ_a + chờ_b) / chờ_tối_đa
 * Sắp xếp giảm dần theo edgeWeight (ưu tiên rawScoreS khi bằng nhau) và chọn lần lượt các cạnh không chung đỉnh.
 */
@Component
@Primary
public class GreedyMaxWeightPairMatcher implements GraphPairMatcher {

    @Override
    public List<WeightedCandidateEdge> findDisjointMatching(List<WeightedCandidateEdge> eligibleEdges) {
        if (eligibleEdges == null || eligibleEdges.isEmpty()) {
            return Collections.emptyList();
        }

        List<WeightedCandidateEdge> sorted = new ArrayList<>(eligibleEdges);
        sorted.sort(Comparator.comparingDouble(WeightedCandidateEdge::edgeWeight).reversed()
                .thenComparing(Comparator.comparingDouble(WeightedCandidateEdge::rawScoreS).reversed())
                .thenComparing(WeightedCandidateEdge::userAId)
                .thenComparing(WeightedCandidateEdge::userBId));

        Set<Long> matchedVertices = new HashSet<>();
        List<WeightedCandidateEdge> matching = new ArrayList<>();

        for (WeightedCandidateEdge edge : sorted) {
            Long uA = edge.userAId();
            Long uB = edge.userBId();
            if (uA == null || uB == null || uA.equals(uB)) continue;
            if (matchedVertices.contains(uA) || matchedVertices.contains(uB)) {
                continue;
            }
            matchedVertices.add(uA);
            matchedVertices.add(uB);
            matching.add(edge);
        }

        return matching;
    }

    @Override
    public String getMatcherName() {
        return "GREEDY_MAX_WEIGHT_DISJOINT";
    }
}
