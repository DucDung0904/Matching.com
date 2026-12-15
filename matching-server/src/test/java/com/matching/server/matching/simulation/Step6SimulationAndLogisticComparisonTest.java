package com.matching.server.matching.simulation;

import com.matching.server.matching.scoring.LogisticScorer.HitAtKComparisonReport;
import com.matching.server.matching.scoring.LogisticScorer.TrainingEvaluationReport;
import com.matching.server.matching.simulation.SyntheticLatentPopulationSimulator.AlgorithmSimulationMetrics;
import com.matching.server.matching.simulation.SyntheticLatentPopulationSimulator.FullSimulationComparisonResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm thử định lượng Bước 6:
 * 1. So sánh 3 chiến lược trên quần thể tổng hợp có sở thích tiềm ẩn (N=120, tách biệt hoàn toàn khỏi CSDL sản phẩm):
 *    - Ngẫu nhiên thuần túy (PURE_RANDOM)
 *    - Chấm điểm S(A,B) thuần túy (SCORE_ONLY_UNCAPPED)
 *    - Chấm điểm S(A,B) + Phân bổ công bằng cap=8 + MMR + Softmax (FAIR_CAPPED_MMR_SOFTMAX)
 * 2. Huấn luyện & so sánh ngoại tuyến trên tập Holdout giữa LogisticScorer và PriorWeightsScorer (ROC-AUC & Hit@5).
 */
class Step6SimulationAndLogisticComparisonTest {

    @Test
    void testThreeAlgorithmsSimulationAndHoldoutLogisticVsPriorComparison() throws Exception {
        SyntheticLatentPopulationSimulator simulator = new SyntheticLatentPopulationSimulator();
        FullSimulationComparisonResult res = simulator.runFullBenchmark(120, 20261125L);

        AlgorithmSimulationMetrics rnd = res.randomBaseline();
        AlgorithmSimulationMetrics uncapped = res.scoreOnlyUncapped();
        AlgorithmSimulationMetrics fair = res.fairCappedMmrSoftmax();
        TrainingEvaluationReport logRep = res.logisticTrainingReport();
        HitAtKComparisonReport hitRep = res.holdoutHitAt5Comparison();

        System.out.println("=========================================================================================================");
        System.out.println(" [STEP 6 SIMULATION] SO SÁNH 3 THUẬT TOÁN TRÊN QUẦN THỂ SỞ THÍCH TIỀM ẨN (N=120, K=5, CAP=8)");
        System.out.println("=========================================================================================================");
        System.out.printf(Locale.US, "%-26s | %-8s | %-12s | %-14s | %-8s | %-9s | %-7s | %-9s%n",
                "Thuật toán", "Hit@5", "Raw Mutual", "Realized Match", "Gini", "Coverage", "MaxExp", "Diversity");
        System.out.println("---------------------------------------------------------------------------------------------------------");
        for (AlgorithmSimulationMetrics m : new AlgorithmSimulationMetrics[]{rnd, uncapped, fair}) {
            System.out.printf(Locale.US, "%-26s | %-8.4f | %-12.4f | %-14.4f | %-8.4f | %-9.4f | %-7d | %-9.4f%n",
                    m.algorithmName(),
                    m.hitAt5Rate(),
                    m.unconstrainedMutualLikeRate(),
                    m.realizedMutualMatchRateWithAttentionCap(),
                    m.exposureGiniCoefficient(),
                    m.catalogCoverageRate(),
                    m.maxCandidateExposure(),
                    m.avgIntraListDiversity());
        }
        System.out.println("---------------------------------------------------------------------------------------------------------");
        System.out.printf(Locale.US,
                " [LOGISTIC vs PRIOR HOLDOUT] Train=%d, Holdout=%d | Logistic AUC=%.4f vs Prior AUC=%.4f | Activated=%s%n",
                logRep.trainSamplesCount(), logRep.holdoutSamplesCount(),
                logRep.logisticRocAuc(), logRep.priorRocAuc(), logRep.activated());
        System.out.printf(Locale.US,
                " [HOLDOUT HIT@5 SLATES]      Users=%d | Logistic Hit@5=%.4f vs Prior Hit@5=%.4f vs Random Hit@5=%.4f%n",
                hitRep.evaluatedUsersCount(), hitRep.logisticHitAtK(), hitRep.priorHitAtK(), hitRep.randomHitAtK());
        System.out.println(" [SVG CHART EXPORTED]        " + res.exportedSvgChartPath().toAbsolutePath());
        System.out.println("=========================================================================================================");

        // 1. Cả 2 thuật toán có chấm điểm S(A,B) đều phải vượt trội hoàn toàn so với Ngẫu nhiên thuần túy về Hit@5 & Tỉ lệ Match thực tế
        assertTrue(fair.hitAt5Rate() > rnd.hitAt5Rate(),
                "Thuật toán S(A,B) + Công bằng phải có Hit@5 cao hơn Ngẫu nhiên thuần túy");
        assertTrue(fair.realizedMutualMatchRateWithAttentionCap() > rnd.realizedMutualMatchRateWithAttentionCap(),
                "Thuật toán S(A,B) + Công bằng phải có tỉ lệ Match hai chiều cao hơn Ngẫu nhiên thuần túy");

        // 2. FAIR_CAPPED_MMR_SOFTMAX phải tôn trọng tuyệt đối ngưỡng cap=8, giảm mạnh hệ số Gini, tăng Độ phủ & Độ đa dạng so với SCORE_ONLY_UNCAPPED
        assertTrue(fair.maxCandidateExposure() <= 8,
                "Phân bổ công bằng không bao giờ vượt quá dailyExposureCap = 8");
        assertTrue(uncapped.maxCandidateExposure() > 8,
                "Khi không có cap, các hồ sơ ngôi sao bị dồn quá nhiều lượt hiển thị");
        assertTrue(fair.exposureGiniCoefficient() < uncapped.exposureGiniCoefficient(),
                "Phân bổ công bằng + MMR + Softmax phải làm giảm rõ rệt Hệ số Gini so với chấm điểm thuần túy");
        assertTrue(fair.catalogCoverageRate() > uncapped.catalogCoverageRate(),
                "Phân bổ công bằng phải tăng Độ phủ danh mục (Coverage) so với chấm điểm thuần túy");
        assertTrue(fair.avgIntraListDiversity() >= uncapped.avgIntraListDiversity(),
                "MMR + Softmax phải duy trì hoặc tăng độ đa dạng nội tại của danh sách 5 gợi ý");

        // 3. LogisticScorer huấn luyện trên >= 200 mẫu phải đạt Holdout ROC-AUC và Holdout Hit@5 tốt hơn hoặc ngang ngửa và vượt ngưỡng kích hoạt so với PriorWeightsScorer
        assertTrue(logRep.activated(), "LogisticScorer phải đủ điều kiện kích hoạt khi Holdout AUC vượt PriorWeightsScorer");
        assertTrue(logRep.logisticRocAuc() > logRep.priorRocAuc(),
                "Holdout ROC-AUC của LogisticScorer phải cao hơn PriorWeightsScorer");
        assertTrue(hitRep.logisticHitAtK() >= hitRep.priorHitAtK() && hitRep.priorHitAtK() > hitRep.randomHitAtK(),
                "Holdout Hit@5 phải thỏa: LogisticScorer >= PriorWeightsScorer > Random");

        // 4. Đảm bảo biểu đồ SVG đã được xuất ra đĩa thành công
        assertTrue(Files.exists(res.exportedSvgChartPath()) && Files.size(res.exportedSvgChartPath()) > 500);
    }
}
