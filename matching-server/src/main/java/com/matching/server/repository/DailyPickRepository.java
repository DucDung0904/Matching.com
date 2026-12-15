package com.matching.server.repository;

import com.matching.server.entity.DailyPick;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface DailyPickRepository extends JpaRepository<DailyPick, Long> {

    List<DailyPick> findByUserIdAndPickDateOrderByRankOrderAsc(Long userId, LocalDate pickDate);

    List<DailyPick> findByPickDate(LocalDate pickDate);

    @Query("SELECT dp.candidateId, COUNT(dp) FROM DailyPick dp WHERE dp.pickDate = :pickDate GROUP BY dp.candidateId")
    List<Object[]> countCandidateAppearancesByDate(@Param("pickDate") LocalDate pickDate);
}
