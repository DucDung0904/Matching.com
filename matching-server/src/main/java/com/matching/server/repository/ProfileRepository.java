package com.matching.server.repository;

import com.matching.server.entity.Profile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface ProfileRepository extends JpaRepository<Profile, Long> {
    Optional<Profile> findByUserId(Long userId);

    @Query("SELECT p FROM Profile p JOIN FETCH p.user WHERE p.user.id <> :currentUserId")
    List<Profile> findAllCandidatesExcept(Long currentUserId);

    @Query("SELECT p FROM Profile p JOIN FETCH p.user WHERE p.user.id IN :userIds")
    List<Profile> findAllByUserIdIn(@org.springframework.data.repository.query.Param("userIds") java.util.Collection<Long> userIds);

    @Query("SELECT p FROM Profile p JOIN FETCH p.user WHERE p.user.id = :userId")
    Optional<Profile> findByUserIdWithUser(@org.springframework.data.repository.query.Param("userId") Long userId);

    @Query("SELECT p FROM Profile p JOIN FETCH p.user")
    List<Profile> findAllWithUser();
}
