package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "impressions")
public class Impression {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "candidate_id", nullable = false)
    private Long candidateId;

    /**
     * DAILY hoặc CONNECT
     */
    @Column(nullable = false, length = 16)
    private String source;

    @Column(name = "shown_at", nullable = false)
    private LocalDateTime shownAt = LocalDateTime.now();

    @Column(name = "dwell_ms", nullable = false)
    private Long dwellMs = 0L;

    /**
     * SHOWN, VIEW, LIKE, SKIP, ACCEPT, DECLINE, EARLY_END, REPORT
     */
    @Column(nullable = false, length = 24)
    private String action = "SHOWN";

    @Column(name = "skip_reason", length = 120)
    private String skipReason;

    @Column(name = "score_at_show", nullable = false)
    private Double scoreAtShow;

    @Column(name = "p_a_to_b", nullable = false)
    private Double pAToB = 0.0;

    @Column(name = "p_b_to_a", nullable = false)
    private Double pBToA = 0.0;

    @Column(name = "features_json", nullable = false, columnDefinition = "TEXT")
    private String featuresJson;

    @Column(name = "reasons_json", nullable = false, columnDefinition = "TEXT")
    private String reasonsJson;

    @Column(name = "algo_version", nullable = false, length = 32)
    private String algoVersion;

    @Column(name = "action_at")
    private LocalDateTime actionAt;

    public Impression() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Long getCandidateId() { return candidateId; }
    public void setCandidateId(Long candidateId) { this.candidateId = candidateId; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public LocalDateTime getShownAt() { return shownAt; }
    public void setShownAt(LocalDateTime shownAt) { this.shownAt = shownAt; }

    public Long getDwellMs() { return dwellMs; }
    public void setDwellMs(Long dwellMs) { this.dwellMs = dwellMs; }

    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }

    public String getSkipReason() { return skipReason; }
    public void setSkipReason(String skipReason) { this.skipReason = skipReason; }

    public Double getScoreAtShow() { return scoreAtShow; }
    public void setScoreAtShow(Double scoreAtShow) { this.scoreAtShow = scoreAtShow; }

    public Double getpAToB() { return pAToB; }
    public void setpAToB(Double pAToB) { this.pAToB = pAToB; }

    public Double getpBToA() { return pBToA; }
    public void setpBToA(Double pBToA) { this.pBToA = pBToA; }

    public String getFeaturesJson() { return featuresJson; }
    public void setFeaturesJson(String featuresJson) { this.featuresJson = featuresJson; }

    public String getReasonsJson() { return reasonsJson; }
    public void setReasonsJson(String reasonsJson) { this.reasonsJson = reasonsJson; }

    public String getAlgoVersion() { return algoVersion; }
    public void setAlgoVersion(String algoVersion) { this.algoVersion = algoVersion; }

    public LocalDateTime getActionAt() { return actionAt; }
    public void setActionAt(LocalDateTime actionAt) { this.actionAt = actionAt; }
}
