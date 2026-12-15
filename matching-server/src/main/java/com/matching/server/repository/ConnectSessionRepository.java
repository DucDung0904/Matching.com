package com.matching.server.repository;

import com.matching.server.entity.ConnectSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ConnectSessionRepository extends JpaRepository<ConnectSession, Long> {

    @Query("SELECT cs FROM ConnectSession cs WHERE cs.status IN ('PROPOSED', 'CONNECTED')")
    List<ConnectSession> findAllActiveSessions();

    @Query("SELECT cs FROM ConnectSession cs WHERE (cs.user1Id = :userId OR cs.user2Id = :userId) AND cs.status IN ('PROPOSED', 'CONNECTED')")
    Optional<ConnectSession> findActiveSessionByUserId(@Param("userId") Long userId);

    @Query("SELECT cs FROM ConnectSession cs WHERE cs.proposedAt >= :since")
    List<ConnectSession> findSessionsProposedSince(@Param("since") LocalDateTime since);
}
