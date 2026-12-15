package com.matching.server.repository;

import com.matching.server.entity.QuestionnaireAnswer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface QuestionnaireAnswerRepository extends JpaRepository<QuestionnaireAnswer, Long> {
    List<QuestionnaireAnswer> findByUserId(Long userId);
    Optional<QuestionnaireAnswer> findByUserIdAndQuestionCode(Long userId, String questionCode);
}
