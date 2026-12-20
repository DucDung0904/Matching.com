package com.matching.server.repository;

import com.matching.server.entity.QuestionnaireAnswer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface QuestionnaireAnswerRepository extends JpaRepository<QuestionnaireAnswer, Long> {
    List<QuestionnaireAnswer> findByUserId(Long userId);
    List<QuestionnaireAnswer> findByUserIdIn(Collection<Long> userIds);
    Optional<QuestionnaireAnswer> findByUserIdAndQuestionCode(Long userId, String questionCode);
}
