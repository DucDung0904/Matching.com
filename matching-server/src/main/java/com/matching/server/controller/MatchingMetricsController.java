package com.matching.server.controller;

import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.connect.LiveConnectEngine.LiveConnectMetricsSnapshot;
import com.matching.server.matching.metrics.MatchingMetricsService;
import com.matching.server.matching.metrics.MatchingMetricsService.DailyRecommendationMetricsDto;
import com.matching.server.matching.metrics.MatchingMetricsService.UnifiedMatchingMetricsDto;
import com.matching.server.matching.scoring.LogisticModelTrainingService;
import com.matching.server.matching.scoring.LogisticScorer.TrainingEvaluationReport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/matching/metrics")
public class MatchingMetricsController {

    private final MatchingMetricsService matchingMetricsService;
    private final LiveConnectEngine liveConnectEngine;
    private final LogisticModelTrainingService trainingService;
    private final boolean adminMetricsEnabled;

    public MatchingMetricsController(
            MatchingMetricsService matchingMetricsService,
            LiveConnectEngine liveConnectEngine,
            LogisticModelTrainingService trainingService,
            @Value("${app.matching.admin-metrics-enabled:true}") boolean adminMetricsEnabled
    ) {
        this.matchingMetricsService = matchingMetricsService;
        this.liveConnectEngine = liveConnectEngine;
        this.trainingService = trainingService;
        this.adminMetricsEnabled = adminMetricsEnabled;
    }

    @GetMapping
    public ResponseEntity<UnifiedMatchingMetricsDto> getAllMetrics(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        if (!adminMetricsEnabled) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(matchingMetricsService.computeUnifiedMetrics(date));
    }

    @GetMapping("/daily")
    public ResponseEntity<DailyRecommendationMetricsDto> getDailyMetrics(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        if (!adminMetricsEnabled) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(matchingMetricsService.computeDailyMetrics(date));
    }

    @GetMapping("/connect")
    public ResponseEntity<LiveConnectMetricsSnapshot> getConnectMetrics() {
        if (!adminMetricsEnabled) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(liveConnectEngine.getMetricsSnapshot());
    }

    @PostMapping("/retrain-logistic")
    public ResponseEntity<TrainingEvaluationReport> retrainLogisticModel() {
        if (!adminMetricsEnabled) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(trainingService.retrainFromDatabaseImpressions());
    }
}
