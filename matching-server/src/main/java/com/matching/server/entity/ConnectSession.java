package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "connect_sessions")
public class ConnectSession {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user1_id", nullable = false)
    private Long user1Id;

    @Column(name = "user2_id", nullable = false)
    private Long user2Id;

    /**
     * PROPOSED, CONNECTED, ENDED, CANCELLED, EXPIRED
     */
    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "compatibility_score", nullable = false)
    private Double compatibilityScore;

    @Column(name = "common_reasons_json", nullable = false, columnDefinition = "TEXT")
    private String commonReasonsJson;

    @Column(name = "features_json", columnDefinition = "TEXT")
    private String featuresJson;

    @Column(name = "algo_version", nullable = false, length = 32)
    private String algoVersion = "prior-v1.0";

    @Column(name = "user1_accepted")
    private Boolean user1Accepted;

    @Column(name = "user2_accepted")
    private Boolean user2Accepted;

    /**
     * CONTINUE_FRIEND, END, REPORT
     */
    @Column(name = "user1_end_choice", length = 24)
    private String user1EndChoice;

    @Column(name = "user2_end_choice", length = 24)
    private String user2EndChoice;

    @Column(name = "end_reason", length = 120)
    private String endReason;

    /**
     * Ràng buộc UNIQUE ở tầng CSDL:
     * Khi phiên đang hoạt động (PROPOSED hoặc CONNECTED), active_guard_user1 = user1_id, active_guard_user2 = user2_id.
     * Khi phiên kết thúc (ENDED, CANCELLED, EXPIRED), cả 2 cột được đặt về NULL (MySQL cho phép nhiều giá trị NULL trên cột UNIQUE).
     */
    @Column(name = "active_guard_user1", unique = true)
    private Long activeGuardUser1;

    @Column(name = "active_guard_user2", unique = true)
    private Long activeGuardUser2;

    @Column(name = "proposed_at", nullable = false)
    private LocalDateTime proposedAt = LocalDateTime.now();

    @Column(name = "connected_at")
    private LocalDateTime connectedAt;

    @Column(name = "ended_at")
    private LocalDateTime endedAt;

    @Column(name = "duration_seconds")
    private Long durationSeconds;

    public ConnectSession() {}

    public void clearActiveGuards() {
        this.activeGuardUser1 = null;
        this.activeGuardUser2 = null;
    }

    public boolean involvesUser(Long userId) {
        return userId != null && (userId.equals(user1Id) || userId.equals(user2Id));
    }

    public Long getPartnerId(Long userId) {
        if (userId == null) return null;
        if (userId.equals(user1Id)) return user2Id;
        if (userId.equals(user2Id)) return user1Id;
        return null;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUser1Id() { return user1Id; }
    public void setUser1Id(Long user1Id) { this.user1Id = user1Id; }

    public Long getUser2Id() { return user2Id; }
    public void setUser2Id(Long user2Id) { this.user2Id = user2Id; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Double getCompatibilityScore() { return compatibilityScore; }
    public void setCompatibilityScore(Double compatibilityScore) { this.compatibilityScore = compatibilityScore; }

    public String getCommonReasonsJson() { return commonReasonsJson; }
    public void setCommonReasonsJson(String commonReasonsJson) { this.commonReasonsJson = commonReasonsJson; }

    public String getFeaturesJson() { return featuresJson; }
    public void setFeaturesJson(String featuresJson) { this.featuresJson = featuresJson; }

    public String getAlgoVersion() { return algoVersion; }
    public void setAlgoVersion(String algoVersion) { this.algoVersion = algoVersion; }

    public Boolean getUser1Accepted() { return user1Accepted; }
    public void setUser1Accepted(Boolean user1Accepted) { this.user1Accepted = user1Accepted; }

    public Boolean getUser2Accepted() { return user2Accepted; }
    public void setUser2Accepted(Boolean user2Accepted) { this.user2Accepted = user2Accepted; }

    public String getUser1EndChoice() { return user1EndChoice; }
    public void setUser1EndChoice(String user1EndChoice) { this.user1EndChoice = user1EndChoice; }

    public String getUser2EndChoice() { return user2EndChoice; }
    public void setUser2EndChoice(String user2EndChoice) { this.user2EndChoice = user2EndChoice; }

    public String getEndReason() { return endReason; }
    public void setEndReason(String endReason) { this.endReason = endReason; }

    public Long getActiveGuardUser1() { return activeGuardUser1; }
    public void setActiveGuardUser1(Long activeGuardUser1) { this.activeGuardUser1 = activeGuardUser1; }

    public Long getActiveGuardUser2() { return activeGuardUser2; }
    public void setActiveGuardUser2(Long activeGuardUser2) { this.activeGuardUser2 = activeGuardUser2; }

    public LocalDateTime getProposedAt() { return proposedAt; }
    public void setProposedAt(LocalDateTime proposedAt) { this.proposedAt = proposedAt; }

    public LocalDateTime getConnectedAt() { return connectedAt; }
    public void setConnectedAt(LocalDateTime connectedAt) { this.connectedAt = connectedAt; }

    public LocalDateTime getEndedAt() { return endedAt; }
    public void setEndedAt(LocalDateTime endedAt) { this.endedAt = endedAt; }

    public Long getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(Long durationSeconds) { this.durationSeconds = durationSeconds; }
}
