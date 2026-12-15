package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "user_stats")
public class UserStats {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "impressions_today", nullable = false)
    private Integer impressionsToday = 0;

    @Column(name = "impressions_date")
    private LocalDate impressionsDate;

    @Column(name = "impressions_total", nullable = false)
    private Integer impressionsTotal = 0;

    @Column(name = "inbound_sessions_count", nullable = false)
    private Integer inboundSessionsCount = 0;

    @Column(name = "replied_sessions_count", nullable = false)
    private Integer repliedSessionsCount = 0;

    @Column(name = "response_rate", nullable = false)
    private Double responseRate = 0.50;

    @Column(name = "last_online_at", nullable = false)
    private LocalDateTime lastOnlineAt = LocalDateTime.now();

    @Column(name = "profile_completion", nullable = false)
    private Double profileCompletion = 0.60;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    public UserStats() {}

    public UserStats(Long userId, Double defaultResponseRate, Double profileCompletion) {
        this.userId = userId;
        this.responseRate = defaultResponseRate != null ? defaultResponseRate : 0.50;
        this.profileCompletion = profileCompletion != null ? profileCompletion : 0.60;
        this.lastOnlineAt = LocalDateTime.now();
        this.updatedAt = LocalDateTime.now();
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Integer getImpressionsToday() { return impressionsToday; }
    public void setImpressionsToday(Integer impressionsToday) { this.impressionsToday = impressionsToday; }

    public LocalDate getImpressionsDate() { return impressionsDate; }
    public void setImpressionsDate(LocalDate impressionsDate) { this.impressionsDate = impressionsDate; }

    public Integer getImpressionsTotal() { return impressionsTotal; }
    public void setImpressionsTotal(Integer impressionsTotal) { this.impressionsTotal = impressionsTotal; }

    public Integer getInboundSessionsCount() { return inboundSessionsCount; }
    public void setInboundSessionsCount(Integer inboundSessionsCount) { this.inboundSessionsCount = inboundSessionsCount; }

    public Integer getRepliedSessionsCount() { return repliedSessionsCount; }
    public void setRepliedSessionsCount(Integer repliedSessionsCount) { this.repliedSessionsCount = repliedSessionsCount; }

    public Double getResponseRate() { return responseRate; }
    public void setResponseRate(Double responseRate) { this.responseRate = responseRate; }

    public LocalDateTime getLastOnlineAt() { return lastOnlineAt; }
    public void setLastOnlineAt(LocalDateTime lastOnlineAt) { this.lastOnlineAt = lastOnlineAt; }

    public Double getProfileCompletion() { return profileCompletion; }
    public void setProfileCompletion(Double profileCompletion) { this.profileCompletion = profileCompletion; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
