package tw.edu.survey.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "question")
public class Question {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "quiz_id", nullable = false)
    private Long quizId;

    @Column(name = "question_no", nullable = false)
    private Integer questionNo;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "type", nullable = false, length = 20)
    private String type;

    @Column(name = "is_required", nullable = false, columnDefinition = "tinyint(1)")
    private Boolean isRequired;

    public static Question create(long quizId, int number, String title, String type, boolean required) {
        var question = new Question();
        question.quizId = quizId;
        question.questionNo = number;
        question.title = title;
        question.type = type;
        question.isRequired = required;
        return question;
    }

    public void revise(String title, String type, boolean required) {
        this.title = title;
        this.type = type;
        this.isRequired = required;
    }

    public Long id() {
        return id;
    }

    public void setNumber(int number) {
        this.questionNo = number;
    }

    public int number() {
        return questionNo;
    }

    public String title() {
        return title;
    }

    public String type() {
        return type;
    }

    public boolean required() {
        return isRequired;
    }
}
