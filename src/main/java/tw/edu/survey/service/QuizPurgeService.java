package tw.edu.survey.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizOperationDao;
import tw.edu.survey.dao.QuizPurgeReceiptDao;
import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.dao.QuizUserDao;

@Service
public class QuizPurgeService {
    static final int TRASH_RETENTION_DAYS = 30;

    private final QuizDao quizzes;
    private final QuizUserDao users;
    private final QuizSubmissionDao submissions;
    private final QuizOperationDao operations;
    private final QuizPurgeReceiptDao receipts;

    QuizPurgeService(QuizDao quizzes, QuizUserDao users, QuizSubmissionDao submissions, QuizOperationDao operations,
            QuizPurgeReceiptDao receipts) {
        this.quizzes = quizzes;
        this.users = users;
        this.submissions = submissions;
        this.operations = operations;
        this.receipts = receipts;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public boolean purgeExpired(long quizId, LocalDateTime cutoff) {
        var owner = quizzes.findOwnerAccount(quizId);
        if (owner.isEmpty()) {
            return false;
        }
        // Keep the account-before-quiz lock order used by manual quiz changes.
        users.lockAccount(owner.get());
        var locked = quizzes.lockQuiz(quizId);
        if (locked.isEmpty()) {
            return false;
        }
        var quiz = locked.get();
        var deletedAt = quiz.deletedAt();
        if (!quiz.ownerAccount().equals(owner.get()) || deletedAt == null || deletedAt.isAfter(cutoff)) {
            return false;
        }
        purgeLockedQuiz(quizId, quiz.version(), Trigger.SCHEDULED);
        return true;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Instant purgeLockedQuiz(long quizId, long version, Trigger trigger) {
        deleteLockedQuiz(quizId, version);
        Instant purgedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        receipts.insert(quizId, LocalDateTime.ofInstant(purgedAt, ZoneOffset.UTC), trigger.name());
        return purgedAt;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteLockedQuiz(long quizId, long version) {
        // Delete the submissions and their answer details before removing referenced question options.
        submissions.deleteForQuizPurge(quizId);
        if (quizzes.purgeTrashed(quizId, version) != 1) {
            throw new Conflict();
        }
        operations.deleteForQuizPurge(quizId);
    }

    public enum Trigger {
        MANUAL, SCHEDULED
    }

    static final class Conflict extends RuntimeException {
    }
}
