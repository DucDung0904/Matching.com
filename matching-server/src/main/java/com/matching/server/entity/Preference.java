package com.matching.server.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.LocalDateTime;

@Entity
@Table(name = "preferences")
public class Preference {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "preferred_gender", nullable = false, length = 16)
    private Gender preferredGender = Gender.ALL;

    @Column(name = "min_age", nullable = false)
    private Integer minAge = 18;

    @Column(name = "max_age", nullable = false)
    private Integer maxAge = 35;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "relationship_goal", nullable = false, length = 32)
    private RelationshipGoal relationshipGoal = RelationshipGoal.SERIOUS_DATING;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    public Preference() {}

    public Preference(Long userId, Gender preferredGender, Integer minAge, Integer maxAge, RelationshipGoal relationshipGoal) {
        this.userId = userId;
        this.preferredGender = preferredGender != null ? preferredGender : Gender.ALL;
        this.minAge = minAge != null ? minAge : 18;
        this.maxAge = maxAge != null ? maxAge : 35;
        this.relationshipGoal = relationshipGoal != null ? relationshipGoal : RelationshipGoal.SERIOUS_DATING;
        this.updatedAt = LocalDateTime.now();
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Gender getPreferredGender() { return preferredGender; }
    public void setPreferredGender(Gender preferredGender) { this.preferredGender = preferredGender; }

    public Integer getMinAge() { return minAge; }
    public void setMinAge(Integer minAge) { this.minAge = minAge; }

    public Integer getMaxAge() { return maxAge; }
    public void setMaxAge(Integer maxAge) { this.maxAge = maxAge; }

    public RelationshipGoal getRelationshipGoal() { return relationshipGoal; }
    public void setRelationshipGoal(RelationshipGoal relationshipGoal) { this.relationshipGoal = relationshipGoal; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
