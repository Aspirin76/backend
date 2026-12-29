package tw.edu.survey.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizDirectoryDao;
import tw.edu.survey.dao.QuizDirectoryDao.QuizRow;

@Service
public class QuizDirectoryService {
    private static final int PAGE_SIZE = 10;
    private static final ZoneId SURVEY_ZONE = ZoneId.of("Asia/Taipei");

    private final QuizManagementAccess access;
    private final QuizDirectoryDao directory;

    QuizDirectoryService(QuizManagementAccess access, QuizDirectoryDao directory) {
        this.access = access;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QuizPage list(String account, int page) {
        var actor = access.requireAdministrator(account);
        String owner = "SUPER_ADMIN".equals(actor.role()) ? null : actor.account();
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = directory.count(owner);
        LocalDate today = LocalDate.now(SURVEY_ZONE);
        List<QuizSummary> items = offset < totalItems
                ? directory.findPage(owner, PAGE_SIZE, offset).stream().map(row -> summarize(row, today)).toList()
                : List.of();
        return new QuizPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    private static QuizSummary summarize(QuizRow row, LocalDate today) {
        return new QuizSummary(row.id(), row.title(), row.createdBy(), row.ownerAccount(), row.startDate(),
                row.endDate(), row.published(), status(row, today), row.shareCode(), row.version(),
                row.createdAt(), row.updatedAt());
    }

    private static Status status(QuizRow row, LocalDate today) {
        if (!row.published()) {
            return Status.DRAFT;
        }
        if (today.isBefore(row.startDate())) {
            return Status.NOT_STARTED;
        }
        if (today.isAfter(row.endDate())) {
            return Status.ENDED;
        }
        return Status.IN_PROGRESS;
    }

    public enum Status {
        DRAFT, NOT_STARTED, IN_PROGRESS, ENDED
    }

    public record QuizSummary(long id, String title, String createdBy, String ownerAccount, LocalDate startDate,
            LocalDate endDate, boolean published, Status status, String shareCode, long version,
            Instant createdAt, Instant updatedAt) {
    }

    public record QuizPage(List<QuizSummary> items, int page, int pageSize, long totalItems, long totalPages) {
    }
}
