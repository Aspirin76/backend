package tw.edu.survey.service;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao.AnswerSummary;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao.OwnSubmissionSummary;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao.SubmissionSummary;

@Service
public class QuizSubmissionDirectoryService {
    private static final int PAGE_SIZE = 10;

    private final QuizManagementAccess access;
    private final QuizSubmissionDao submissions;
    private final QuizSubmissionDirectoryDao directory;

    QuizSubmissionDirectoryService(QuizManagementAccess access, QuizSubmissionDao submissions,
            QuizSubmissionDirectoryDao directory) {
        this.access = access;
        this.submissions = submissions;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SubmissionPage list(String account, long quizId, int page) {
        access.requireManager(account, quizId);
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = submissions.countByQuizId(quizId);
        var items = offset < totalItems
                ? directory.findPage(quizId, PAGE_SIZE, offset) : List.<SubmissionSummary>of();
        return new SubmissionPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OwnSubmissionPage listOwn(String account, int page) {
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = submissions.countByUserAccount(account);
        List<OwnSubmissionSummary> items = offset < totalItems
                ? directory.findOwnPage(account, PAGE_SIZE, offset) : List.of();
        return new OwnSubmissionPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<SubmissionDetail> findDetail(String account, long quizId, long submissionId) {
        access.requireManager(account, quizId);
        return submissions.findByIdAndQuizId(submissionId, quizId).map(submission -> new SubmissionDetail(
                submission.id(), submission.quizId(), submission.userAccount(),
                new RespondentSnapshot(submission.nameSnapshot(), submission.phoneSnapshot(), submission.emailSnapshot(),
                        submission.ageSnapshot()),
                submission.submitTime().toInstant(ZoneOffset.UTC), submission.updatedAt().toInstant(ZoneOffset.UTC),
                submission.version(), directory.findAnswers(quizId, submissionId)));
    }

    public record SubmissionDetail(long submissionId, long quizId, String account, RespondentSnapshot snapshot,
            Instant submittedAt, Instant updatedAt, long submissionVersion, List<AnswerSummary> answers) {
    }

    public record RespondentSnapshot(String name, String phone, String email, short age) {
    }

    public record OwnSubmissionPage(List<OwnSubmissionSummary> items, int page, int pageSize, long totalItems,
            long totalPages) {
    }

    public record SubmissionPage(List<SubmissionSummary> items, int page, int pageSize, long totalItems, long totalPages) {
    }
}
