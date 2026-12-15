package com.matching.server.repository;

import com.matching.server.entity.ProfileInterest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ProfileInterestRepository extends JpaRepository<ProfileInterest, ProfileInterest.Pk> {

    List<ProfileInterest> findByUserId(Long userId);

    List<ProfileInterest> findByUserIdIn(java.util.Collection<Long> userIds);

    @Modifying
    @Query("DELETE FROM ProfileInterest pi WHERE pi.userId = :userId")
    void deleteAllByUserId(@Param("userId") Long userId);

    @Query("SELECT pi.interestId, COUNT(DISTINCT pi.userId) FROM ProfileInterest pi GROUP BY pi.interestId")
    List<Object[]> countUsersPerInterest();
}
