package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(
    name = "questionnaire_answers",
    uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "question_code"})
)
public class QuestionnaireAnswer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "question_code", nullable = false, length = 32)
    private String questionCode;

    /**
     * Giá trị trả lời trên thang chuẩn 1..5
     */
    @Column(name = "answer_value", nullable = false)
    private Integer answerValue;

    /**
     * Mức quan trọng của câu hỏi với người dùng này: 1 (Ít quan trọng), 2 (Quan trọng), 3 (Rất quan trọng)
     */
    @Column(name = "importance_weight", nullable = false)
    private Integer importanceWeight = 2;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    public QuestionnaireAnswer() {}

    public QuestionnaireAnswer(Long userId, String questionCode, Integer answerValue, Integer importanceWeight) {
        this.userId = userId;
        this.questionCode = questionCode;
        this.answerValue = answerValue;
        this.importanceWeight = importanceWeight != null ? importanceWeight : 2;
        this.updatedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getQuestionCode() { return questionCode; }
    public void setQuestionCode(String questionCode) { this.questionCode = questionCode; }

    public Integer getAnswerValue() { return answerValue; }
    public void setAnswerValue(Integer answerValue) { this.answerValue = answerValue; }

    public Integer getImportanceWeight() { return importanceWeight; }
    public void setImportanceWeight(Integer importanceWeight) { this.importanceWeight = importanceWeight; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
