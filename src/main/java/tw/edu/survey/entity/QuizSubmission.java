package tw.edu.survey.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "quiz_submission")
public class QuizSubmission {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "quiz_id", nullable = false)
    private Long quizId;

    @Column(name = "user_account", nullable = false, length = 50)
    private String userAccount;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "submit_time", nullable = false, columnDefinition = "datetime")
    private LocalDateTime submitTime;

    @Column(name = "name_snapshot", nullable = false, length = 100)
    private String nameSnapshot;

    @Column(name = "phone_snapshot", nullable = false, length = 50)
    private String phoneSnapshot;

    @Column(name = "email_snapshot", nullable = false, length = 100)
    private String emailSnapshot;

    @Column(name = "age_snapshot", nullable = false)
    private Short ageSnapshot;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime updatedAt;

    public static QuizSubmission firstResponse(long quizId, QuizUser respondent, short age,
            LocalDateTime submitTime) {
        var submission = new QuizSubmission();
        submission.quizId = quizId;
        submission.userAccount = respondent.account();
        submission.submitTime = submitTime;
        submission.nameSnapshot = respondent.name();
        submission.phoneSnapshot = respondent.phone();
        submission.emailSnapshot = respondent.email();
        submission.ageSnapshot = age;
        submission.updatedAt = submitTime;
        return submission;
    }

    public long id() {
        return id;
    }

    public long quizId() {
        return quizId;
    }

    public Long version() {
        return version;
    }

    public String userAccount() {
        return userAccount;
    }

    public String nameSnapshot() {
        return nameSnapshot;
    }

    public String phoneSnapshot() {
        return phoneSnapshot;
    }

    public String emailSnapshot() {
        return emailSnapshot;
    }

    public short ageSnapshot() {
        return ageSnapshot;
    }

    public LocalDateTime updatedAt() {
        return updatedAt;
    }

    public LocalDateTime submitTime() {
        return submitTime;
    }
}
