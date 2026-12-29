package tw.edu.survey.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "quiz_answer_detail")
public class QuizAnswerDetail {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "submission_id", nullable = false)
    private Long submissionId;

    @Column(name = "question_id", nullable = false)
    private Long questionId;

    @Column(name = "selected_option_id")
    private Long selectedOptionId;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "answer_text", columnDefinition = "text")
    private String answerText;

    public long questionId() {
        return questionId;
    }

    public Long selectedOptionId() {
        return selectedOptionId;
    }

    public String answerText() {
        return answerText;
    }

    public void reviseText(String text) {
        this.answerText = text;
    }

    public static QuizAnswerDetail create(long submissionId, long questionId, Long optionId, String text) {
        var detail = new QuizAnswerDetail();
        detail.submissionId = submissionId;
        detail.questionId = questionId;
        detail.selectedOptionId = optionId;
        detail.answerText = text;
        return detail;
    }
}
