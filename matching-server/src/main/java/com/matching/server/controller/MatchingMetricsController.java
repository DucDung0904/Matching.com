package com.matching.server.controller;

import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.connect.LiveConnectEngine.LiveConnectMetricsSnapshot;
import com.matching.server.matching.metrics.MatchingMetricsService;
import com.matching.server.matching.metrics.MatchingMetricsService.DailyRecommendationMetricsDto;
import com.matching.server.matching.metrics.MatchingMetricsService.UnifiedMatchingMetricsDto;
import com.matching.server.matching.scoring.LogisticModelTrainingService;
import com.matching.server.matching.scoring.LogisticScorer.TrainingEvaluationReport;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/matching/metrics")
public class MatchingMetricsController {

    private final MatchingMetricsService matchingMetricsService;
    private final LiveConnectEngine liveConnectEngine;
    private final LogisticModelTrainingService trainingService;

    public MatchingMetricsController(
            MatchingMetricsService matchingMetricsService,
            LiveConnectEngine liveConnectEngine,
            LogisticModelTrainingService trainingService
    ) {
        this.matchingMetricsService = matchingMetricsService;
        this.liveConnectEngine = liveConnectEngine;
        this.trainingService = trainingService;
    }

    @GetMapping
    public ResponseEntity<UnifiedMatchingMetricsDto> getAllMetrics(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        return ResponseEntity.ok(matchingMetricsService.computeUnifiedMetrics(date));
    }

    @GetMapping("/daily")
    public ResponseEntity<DailyRecommendationMetricsDto> getDailyMetrics(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        return ResponseEntity.ok(matchingMetricsService.computeDailyMetrics(date));
    }

    @GetMapping("/connect")
    public ResponseEntity<LiveConnectMetricsSnapshot> getConnectMetrics() {
        return ResponseEntity.ok(liveConnectEngine.getMetricsSnapshot());
    }

    @PostMapping("/retrain-logistic")
    public ResponseEntity<TrainingEvaluationReport> retrainLogisticModel() {
        return ResponseEntity.ok(trainingService.retrainFromDatabaseImpressions());
    }
}
