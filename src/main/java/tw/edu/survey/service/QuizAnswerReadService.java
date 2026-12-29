package tw.edu.survey.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizDirectoryDao;
import tw.edu.survey.dao.QuizDirectoryDao.AnswerableQuizRow;
import tw.edu.survey.service.QuizQuestionReader.Item;

@Service
public class QuizAnswerReadService {
    private static final int PAGE_SIZE = 10;
    private static final ZoneId SURVEY_ZONE = ZoneId.of("Asia/Taipei");

    private final QuizDao quizzes;
    private final QuizQuestionReader questions;

    private final QuizDirectoryDao directory;

    QuizAnswerReadService(QuizDao quizzes, QuizQuestionReader questions, QuizDirectoryDao directory) {
        this.quizzes = quizzes;
        this.questions = questions;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AnswerableQuizPage list(String account, int page) {
        LocalDate today = LocalDate.now(SURVEY_ZONE);
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = directory.countAnswerable(account, today);
        List<AnswerableQuizRow> items = offset < totalItems
                ? directory.findAnswerablePage(account, today, PAGE_SIZE, offset)
                : List.of();
        return new AnswerableQuizPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AnswerForm find(String account, String shareCode) {
        var quiz = quizzes.findOpenByShareCode(shareCode, LocalDate.now(SURVEY_ZONE))
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到開放填答的問卷"));
        if (!quiz.allowsAnswerFrom(account)) {
            throw new Rejected(HttpStatus.FORBIDDEN, "問卷建立者與現任管理者無法填答此問卷");
        }
        return new AnswerForm(quiz.id(), quiz.title(), quiz.description(), quiz.startDate(), quiz.endDate(),
                quiz.version(), questions.findByQuizId(quiz.id()));
    }

    public record AnswerableQuizPage(List<AnswerableQuizRow> items, int page, int pageSize, long totalItems,
            long totalPages) {
    }

    public record AnswerForm(long id, String title, String description, LocalDate startDate, LocalDate endDate,
            long version, List<Item> questions) {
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
