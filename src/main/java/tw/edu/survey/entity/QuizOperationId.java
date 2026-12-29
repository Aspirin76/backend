package tw.edu.survey.entity;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public class QuizOperationId implements Serializable {
    @Column(name = "user_account", nullable = false, length = 50)
    private String userAccount;

    @Column(name = "operation_id", nullable = false, length = 36, columnDefinition = "char(36)")
    private String operationId;

    protected QuizOperationId() {
    }

    public QuizOperationId(String userAccount, String operationId) {
        this.userAccount = userAccount;
        this.operationId = operationId;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof QuizOperationId id
                && Objects.equals(userAccount, id.userAccount)
                && Objects.equals(operationId, id.operationId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userAccount, operationId);
    }
}
