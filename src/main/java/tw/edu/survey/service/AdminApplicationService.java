package tw.edu.survey.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.AdminApplicationDao;
import tw.edu.survey.dao.AdminApplicationDao.ApplicationSummary;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.QuizUser;

@Service
public class AdminApplicationService {
    private static final int PAGE_SIZE = 10;

    private final QuizUserDao users;
    private final AdminApplicationDao applications;

    public AdminApplicationService(QuizUserDao users, AdminApplicationDao applications) {
        this.users = users;
        this.applications = applications;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApplicationPage list(Status status, int page) {
        long offset = (page - 1L) * PAGE_SIZE;
        long totalItems = applications.countByStatus(status.name());
        List<ApplicationSummary> items = offset < totalItems
                ? applications.findPage(status.name(), PAGE_SIZE, offset) : List.of();
        return new ApplicationPage(items, page, PAGE_SIZE, totalItems, Math.ceilDiv(totalItems, PAGE_SIZE));
    }

    public enum Status {
        PENDING, APPROVED, REJECTED
    }

    public record ApplicationPage(List<ApplicationSummary> items, int page, int pageSize,
            long totalItems, long totalPages) {
    }

    @Transactional
    public long submit(String account, String reason) {
        // Serialize submission with role changes for this account.
        var applicant = users.lockAccount(account)
                .filter(user -> hasActiveRole(user, "MEMBER"))
                .orElseThrow(() -> new Rejected(Rejection.INELIGIBLE));

        try {
            return applications.insertPending(applicant.account(), reason.strip());
        } catch (DuplicateKeyException duplicatePending) {
            // The pending application is the only unique key supplied by this insert.
            throw new Rejected(Rejection.ALREADY_PENDING);
        }
    }

    @Transactional
    public void review(long id, String reviewer, Decision decision, String note) {
        String reviewNote = note == null || note.isBlank() ? null : note.strip();
        if (decision == Decision.REJECTED && reviewNote == null) {
            throw new Rejected(Rejection.NOTE_REQUIRED);
        }

        String applicant = applications.findApplicant(id)
                .orElseThrow(() -> new Rejected(Rejection.NOT_FOUND));
        // Lock account rows before changing the application, in the same order for every review.
        var accounts = users.lockAccounts(List.of(applicant, reviewer));
        if (accounts.stream().noneMatch(user -> user.account().equals(reviewer) && hasActiveRole(user, "SUPER_ADMIN"))) {
            throw new Rejected(Rejection.INELIGIBLE);
        }

        if (applicant.equals(reviewer)) {
            throw new Rejected(Rejection.SELF_REVIEW);
        }

        if (!applications.reviewPending(id, reviewer, decision.name(), reviewNote)) {
            throw new Rejected(Rejection.ALREADY_REVIEWED);
        }
        if (decision == Decision.APPROVED) {
            var member = accounts.stream()
                    .filter(user -> user.account().equals(applicant) && hasActiveRole(user, "MEMBER"))
                    .findFirst().orElseThrow(() -> new Rejected(Rejection.APPLICANT_INELIGIBLE));
            member.promoteToAdmin(LocalDateTime.now(ZoneOffset.UTC));
        }
    }

    private static boolean hasActiveRole(QuizUser user, String role) {
        return user.isVerified() && !user.isSuspended() && role.equals(user.role());
    }

    public enum Decision {
        APPROVED, REJECTED
    }

    public enum Rejection {
        INELIGIBLE, ALREADY_PENDING, NOTE_REQUIRED, NOT_FOUND, ALREADY_REVIEWED, APPLICANT_INELIGIBLE,
        SELF_REVIEW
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
