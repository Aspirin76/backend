package tw.edu.survey.service;

import static tw.edu.survey.service.QuizPurgeService.TRASH_RETENTION_DAYS;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizTrashDirectoryDao;

@Service
public class QuizTrashDirectoryService {
    private static final int PAGE_SIZE = 10;

    private final QuizManagementAccess access;
    private final QuizTrashDirectoryDao directory;

    QuizTrashDirectoryService(QuizManagementAccess access, QuizTrashDirectoryDao directory) {
        this.access = access;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TrashPage list(String account, int page) {
        var actor = access.requireAdministrator(account);
        String owner = "SUPER_ADMIN".equals(actor.role()) ? null : actor.account();
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = directory.count(owner);
        List<TrashedQuizSummary> items = offset < totalItems
                ? directory.findPage(owner, PAGE_SIZE, offset).stream()
                        .map(row -> new TrashedQuizSummary(row.id(), row.title(), row.createdBy(), row.ownerAccount(),
                                row.version(), row.deletedAt(), row.deletedAt().plus(TRASH_RETENTION_DAYS, ChronoUnit.DAYS)))
                        .toList()
                : List.of();
        return new TrashPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    public record TrashedQuizSummary(long id, String title, String createdBy, String ownerAccount, long version,
            Instant deletedAt, Instant expiresAt) {
    }

    public record TrashPage(List<TrashedQuizSummary> items, int page, int pageSize, long totalItems, long totalPages) {
    }
}
