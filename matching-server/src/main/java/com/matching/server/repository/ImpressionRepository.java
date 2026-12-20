package com.matching.server.repository;

import com.matching.server.entity.Impression;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ImpressionRepository extends JpaRepository<Impression, Long> {

    List<Impression> findByUserIdOrderByShownAtDesc(Long userId);

    @Query("SELECT i FROM Impression i WHERE i.userId = :userId AND i.action = 'SKIP' AND i.shownAt >= :since")
    List<Impression> findRecentSkipsByUserId(@Param("userId") Long userId, @Param("since") LocalDateTime since);

    @Query("SELECT i FROM Impression i WHERE i.userId = :userId AND i.action = 'LIKE'")
    List<Impression> findLikesByUserId(@Param("userId") Long userId);

    @Query("SELECT COUNT(i) FROM Impression i WHERE i.action IN ('LIKE', 'SKIP', 'ACCEPT', 'DECLINE', 'EARLY_END', 'REPORT')")
    long countLabeledImpressions();

    @Query("SELECT i.userId, i.candidateId, i.action, i.actionAt, i.shownAt FROM Impression i")
    List<Object[]> findLightweightSignals();
}
