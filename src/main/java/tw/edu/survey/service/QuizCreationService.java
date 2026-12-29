package tw.edu.survey.service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;
import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizOperationDao;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.Quiz;
import tw.edu.survey.entity.QuizOperation;
import tw.edu.survey.entity.QuizOperationId;

@Service
public class QuizCreationService {
    private static final String ACTION = "CREATE";

    private final QuizDao quizzes;
    private final QuizOperationDao operations;
    private final QuizUserDao users;
    private final JsonMapper json;

    public QuizCreationService(QuizDao quizzes, QuizOperationDao operations, QuizUserDao users, JsonMapper json) {
        this.quizzes = quizzes;
        this.operations = operations;
        this.users = users;
        this.json = json;
    }

    @Transactional
    public CreatedQuiz create(String account, UUID operationId, String title, String description,
            LocalDate startDate, LocalDate endDate) {
        // Serialize creation with a concurrent retry, suspension, or demotion of this account.
        var creator = users.lockAccount(account)
                .filter(user -> user.account().equals(account) && user.isVerified() && !user.isSuspended()
                        && ("ADMIN".equals(user.role()) || "SUPER_ADMIN".equals(user.role())))
                .orElseThrow(() -> new Rejected(Rejection.FORBIDDEN));
        var draft = new DraftContent(title.strip(), description.strip(), startDate, endDate);
        if (!QuizBasicFields.validDates(draft.startDate(), draft.endDate())) {
            throw new Rejected(Rejection.INVALID_DATES);
        }
        if (!QuizBasicFields.fitsDescription(draft.description())) {
            throw new Rejected(Rejection.DESCRIPTION_TOO_LONG);
        }

        var id = new QuizOperationId(creator.account(), operationId.toString());
        byte[] requestHash = hash(draft);
        var previous = operations.findById(id);
        if (previous.isPresent()) {
            var operation = previous.get();
            if (!ACTION.equals(operation.action()) || !MessageDigest.isEqual(requestHash, operation.requestHash())) {
                throw new Rejected(Rejection.OPERATION_CONFLICT);
            }
            return json.readValue(operation.resultJson(), CreatedQuiz.class);
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var createdAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        var quiz = quizzes.saveAndFlush(Quiz.newDraft(draft.title(), draft.description(), draft.startDate(),
                draft.endDate(), creator.account(), createdAt));
        var result = new CreatedQuiz(quiz.id(), creator.account(), creator.account(), false, "DRAFT",
                quiz.version(), quiz.shareCode(), now);
        operations.save(QuizOperation.completed(id, ACTION, quiz.id(), requestHash,
                json.writeValueAsString(result), createdAt));
        return result;
    }

    private byte[] hash(DraftContent draft) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(draft));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable.", failure);
        }
    }

    private record DraftContent(String title, String description, LocalDate startDate, LocalDate endDate) {
    }

    public record CreatedQuiz(long id, String createdBy, String ownerAccount, boolean published, String status,
            long version, String shareCode, Instant createdAt) {
    }

    public enum Rejection {
        FORBIDDEN, INVALID_DATES, DESCRIPTION_TOO_LONG, OPERATION_CONFLICT
    }

    public static final class Rejected extends RuntimeException {
        private final Rejection reason;

        private Rejected(Rejection reason) {
            this.reason = reason;
        }

        public Rejection reason() {
            return reason;
        }
    }
}
