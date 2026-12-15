package com.matching.server.entity;

import jakarta.persistence.*;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Table(name = "profile_interests")
@IdClass(ProfileInterest.Pk.class)
public class ProfileInterest {

    public static class Pk implements Serializable {
        private Long userId;
        private Long interestId;

        public Pk() {}

        public Pk(Long userId, Long interestId) {
            this.userId = userId;
            this.interestId = interestId;
        }

        public Long getUserId() { return userId; }
        public void setUserId(Long userId) { this.userId = userId; }

        public Long getInterestId() { return interestId; }
        public void setInterestId(Long interestId) { this.interestId = interestId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Pk pk)) return false;
            return Objects.equals(userId, pk.userId) && Objects.equals(interestId, pk.interestId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(userId, interestId);
        }
    }

    @Id
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Id
    @Column(name = "interest_id", nullable = false)
    private Long interestId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public ProfileInterest() {}

    public ProfileInterest(Long userId, Long interestId) {
        this.userId = userId;
        this.interestId = interestId;
        this.createdAt = LocalDateTime.now();
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Long getInterestId() { return interestId; }
    public void setInterestId(Long interestId) { this.interestId = interestId; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
