package com.matching.server.repository;

import com.matching.server.entity.MatchRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface MatchRecordRepository extends JpaRepository<MatchRecord, Long> {

    @Query("SELECT m FROM MatchRecord m JOIN FETCH m.user1 JOIN FETCH m.user2 " +
           "WHERE m.user1.id = :userId OR m.user2.id = :userId ORDER BY m.matchedAt DESC")
    List<MatchRecord> findAllByUserId(Long userId);

    @Query("SELECT m FROM MatchRecord m WHERE " +
           "(m.user1.id = :u1 AND m.user2.id = :u2) OR (m.user1.id = :u2 AND m.user2.id = :u1)")
    Optional<MatchRecord> findBetweenUsers(Long u1, Long u2);
}
