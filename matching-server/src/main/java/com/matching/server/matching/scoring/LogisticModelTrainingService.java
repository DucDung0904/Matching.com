package com.matching.server.matching.scoring;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Impression;
import com.matching.server.matching.scoring.LogisticScorer.LabeledImpressionSample;
import com.matching.server.matching.scoring.LogisticScorer.TrainingEvaluationReport;
import com.matching.server.repository.ImpressionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Dịch vụ huấn luyện và kiểm định ngoại tuyến LogisticScorer từ bảng impressions thật trong CSDL:
 * - Nhãn dương (1): LIKE, ACCEPT
 * - Nhãn âm (0): SKIP, DECLINE, EARLY_END, REPORT
 * - Chỉ bật LogisticScorer khi đủ ngưỡng mẫu cấu hình (mặc định >= 200) và Holdout ROC-AUC vượt PriorWeightsScorer.
 */
@Service
public class LogisticModelTrainingService {

    private static final Logger log = LoggerFactory.getLogger(LogisticModelTrainingService.class);

    private static final Set<String> POSITIVE_ACTIONS = Set.of("LIKE", "ACCEPT");
    private static final Set<String> NEGATIVE_ACTIONS = Set.of("SKIP", "DECLINE", "EARLY_END", "REPORT");

    public record ScorerModelStatusDto(
            String activeAlgoVersion,
            boolean logisticActivated,
            long labeledImpressionsInDatabase,
            int minRequiredLabeledImpressions,
            double lastLogisticHoldoutAuc,
            double lastPriorHoldoutAuc,
            double interceptBeta0,
            Map<String, Double> logisticCoefficients
    ) {}

    private final ImpressionRepository impressionRepository;
    private final LogisticScorer logisticScorer;
    private final MatchingScoringManager scoringManager;
    private final MatchingProperties properties;
    private final ObjectMapper objectMapper;

    public LogisticModelTrainingService(
            ImpressionRepository impressionRepository,
            LogisticScorer logisticScorer,
            MatchingScoringManager scoringManager,
            MatchingProperties properties,
            ObjectMapper objectMapper
    ) {
        this.impressionRepository = impressionRepository;
        this.logisticScorer = logisticScorer;
        this.scoringManager = scoringManager;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public TrainingEvaluationReport retrainFromDatabaseImpressions() {
        List<Impression> all = impressionRepository.findAll();
        List<LabeledImpressionSample> samples = new ArrayList<>();

        for (Impression imp : all) {
            String act = imp.getAction() != null ? imp.getAction().trim().toUpperCase(Locale.ROOT) : "";
            Integer label = null;
            if (POSITIVE_ACTIONS.contains(act)) {
                label = 1;
            } else if (NEGATIVE_ACTIONS.contains(act)) {
                label = 0;
            }
            if (label == null) continue;

            double[] vec = parseFeatureVector(imp.getFeaturesJson());
            if (vec != null) {
                samples.add(new LabeledImpressionSample(vec, label));
            }
        }

        TrainingEvaluationReport report = logisticScorer.trainAndEvaluate(samples);
        log.info("[LogisticTrainer] Đánh giá từ CSDL thật ({} mẫu có nhãn): {}", samples.size(), report.reason());
        return report;
    }

    @Transactional(readOnly = true)
    public ScorerModelStatusDto getModelStatus() {
        long labeledCount = impressionRepository.countLabeledImpressions();
        return new ScorerModelStatusDto(
                scoringManager.getAlgoVersion(),
                logisticScorer.isActivated(),
                labeledCount,
                properties.getScoring().getLogisticMinLabeledImpressions(),
                logisticScorer.getLastLogisticAuc(),
                logisticScorer.getLastPriorAuc(),
                logisticScorer.getBeta0(),
                logisticScorer.getCoefficientsMap()
        );
    }

    private double[] parseFeatureVector(String featuresJson) {
        if (featuresJson == null || featuresJson.isBlank()) return null;
        try {
            Map<String, Double> map = objectMapper.readValue(featuresJson, new TypeReference<Map<String, Double>>() {});
            double[] vec = new double[LogisticScorer.FEATURE_ORDER.size()];
            for (int i = 0; i < LogisticScorer.FEATURE_ORDER.size(); i++) {
                Double val = map.get(LogisticScorer.FEATURE_ORDER.get(i));
                vec[i] = val != null ? val : 0.0;
            }
            return vec;
        } catch (Exception e) {
            return null;
        }
    }
}
