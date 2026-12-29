package tw.edu.survey.service;


import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.service.QuizQuestionReader.Item;

@Service
public class QuizDraftService {
    private final QuizDao quizzes;
    private final QuizUserDao users;
    private final QuizQuestionReader questions;
    private final QuizSubmissionDao submissions;

    public QuizDraftService(QuizDao quizzes, QuizUserDao users, QuizQuestionReader questions, QuizSubmissionDao submissions) {
        this.quizzes = quizzes;
        this.users = users;
        this.questions = questions;
        this.submissions = submissions;
    }

    // Keep the quiz version and its questions in the same database snapshot.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Draft find(String account, long id) {
        var actor = users.findById(account)
                .filter(user -> user.account().equals(account) && user.isVerified() && !user.isSuspended()
                        && ("ADMIN".equals(user.role()) || "SUPER_ADMIN".equals(user.role())))
                .orElseThrow(() -> new Rejected(HttpStatus.FORBIDDEN, "權限不足"));
        var quiz = quizzes.findById(id).orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到問卷"));
        if (!"SUPER_ADMIN".equals(actor.role()) && !quiz.ownerAccount().equals(actor.account())) {
            throw new Rejected(HttpStatus.FORBIDDEN, "權限不足");
        }
        if (!quiz.isDraft()) {
            throw new Rejected(HttpStatus.CONFLICT, "此問卷目前不是草稿");
        }

        var items = questions.findByQuizId(id);
        return new Draft(quiz.id(), quiz.title(), quiz.description(), quiz.startDate(), quiz.endDate(),
                quiz.createdBy(), quiz.ownerAccount(), quiz.version(), "DRAFT", false,
                quiz.createdAt().toInstant(ZoneOffset.UTC), quiz.updatedAt().toInstant(ZoneOffset.UTC),
                !submissions.existsByQuizId(id), items);
    }

    public record Draft(long id, String title, String description, LocalDate startDate, LocalDate endDate,
            String createdBy, String ownerAccount, long version, String status, boolean published,
            Instant createdAt, Instant updatedAt, boolean questionsEditable, List<Item> questions) {
    }

    public static final class Rejected extends RuntimeException {
        private final HttpStatus status;

        private Rejected(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }
}
