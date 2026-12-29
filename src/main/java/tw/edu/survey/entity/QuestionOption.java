package tw.edu.survey.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "question_option")
public class QuestionOption {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "question_id", nullable = false)
    private Long questionId;

    @Column(name = "option_no", nullable = false)
    private Integer optionNo;

    @Column(name = "option_text", nullable = false, length = 255)
    private String optionText;

    public static QuestionOption create(long questionId, int number, String text) {
        var option = new QuestionOption();
        option.questionId = questionId;
        option.optionNo = number;
        option.optionText = text;
        return option;
    }

    public void setNumber(int number) {
        this.optionNo = number;
    }

    public void revise(int number, String text) {
        setNumber(number);
        this.optionText = text;
    }

    public Long id() {
        return id;
    }

    public long questionId() {
        return questionId;
    }

    public int number() {
        return optionNo;
    }

    public String text() {
        return optionText;
    }
}
