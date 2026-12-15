package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(
    name = "daily_picks",
    uniqueConstraints = {
        @UniqueConstraint(columnNames = {"user_id", "pick_date", "candidate_id"}),
        @UniqueConstraint(columnNames = {"user_id", "pick_date", "rank_order"})
    }
)
public class DailyPick {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "pick_date", nullable = false)
    private LocalDate pickDate;

    @Column(name = "rank_order", nullable = false)
    private Integer rankOrder;

    @Column(name = "candidate_id", nullable = false)
    private Long candidateId;

    @Column(name = "is_exploration_slot", nullable = false)
    private boolean explorationSlot = false;

    @Column(nullable = false)
    private Double score;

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

    /**
     * PENDING, VIEWED, LIKED, SKIPPED
     */
    @Column(nullable = false, length = 16)
    private String status = "PENDING";

    @Column(name = "skip_reason", length = 120)
    private String skipReason;

    @Column(name = "impression_id")
    private Long impressionId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    public DailyPick() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public LocalDate getPickDate() { return pickDate; }
    public void setPickDate(LocalDate pickDate) { this.pickDate = pickDate; }

    public Integer getRankOrder() { return rankOrder; }
    public void setRankOrder(Integer rankOrder) { this.rankOrder = rankOrder; }

    public Long getCandidateId() { return candidateId; }
    public void setCandidateId(Long candidateId) { this.candidateId = candidateId; }

    public boolean isExplorationSlot() { return explorationSlot; }
    public void setExplorationSlot(boolean explorationSlot) { this.explorationSlot = explorationSlot; }

    public Double getScore() { return score; }
    public void setScore(Double score) { this.score = score; }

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

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getSkipReason() { return skipReason; }
    public void setSkipReason(String skipReason) { this.skipReason = skipReason; }

    public Long getImpressionId() { return impressionId; }
    public void setImpressionId(Long impressionId) { this.impressionId = impressionId; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
