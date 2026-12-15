package com.matching.server.repository;

import com.matching.server.entity.UserBlock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface UserBlockRepository extends JpaRepository<UserBlock, Long> {

    List<UserBlock> findByActorId(Long actorId);

    Optional<UserBlock> findByActorIdAndTargetId(Long actorId, Long targetId);

    /**
     * Lấy tất cả cặp chặn/báo cáo liên quan tới userId theo cả 2 chiều (actor hoặc target).
     */
    @Query("SELECT ub FROM UserBlock ub WHERE ub.actorId = :userId OR ub.targetId = :userId")
    List<UserBlock> findAllInvolvingUser(@Param("userId") Long userId);

    default java.util.Set<Long> findBlockedPartnerIdsBidirectional(Long userId) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        if (userId == null) return ids;
        for (UserBlock b : findAllInvolvingUser(userId)) {
            if (!java.util.Objects.equals(b.getActorId(), userId)) ids.add(b.getActorId());
            if (!java.util.Objects.equals(b.getTargetId(), userId)) ids.add(b.getTargetId());
        }
        return ids;
    }
}
