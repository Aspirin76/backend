package tw.edu.survey.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "quiz_operation")
public class QuizOperation {
    @EmbeddedId
    private QuizOperationId id;

    @Column(name = "action", nullable = false, length = 24)
    private String action;

    @Column(name = "quiz_id")
    private Long quizId;

    @JdbcTypeCode(SqlTypes.BINARY)
    @Column(name = "request_hash", nullable = false, length = 32, columnDefinition = "binary(32)")
    private byte[] requestHash;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_json", nullable = false, columnDefinition = "json")
    private String resultJson;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "completed_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime completedAt;

    public static QuizOperation completed(QuizOperationId id, String action, long quizId, byte[] requestHash,
            String resultJson, LocalDateTime now) {
        var operation = new QuizOperation();
        operation.id = id;
        operation.action = action;
        operation.quizId = quizId;
        operation.requestHash = requestHash.clone();
        operation.resultJson = resultJson;
        operation.completedAt = now;
        return operation;
    }

    public String action() {
        return action;
    }

    public byte[] requestHash() {
        return requestHash.clone();
    }

    public String resultJson() {
        return resultJson;
    }
}
