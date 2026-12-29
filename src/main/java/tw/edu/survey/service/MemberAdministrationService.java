package tw.edu.survey.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.QuizUser;

@Service
public class MemberAdministrationService {
    private final QuizUserDao users;
    private final QuizDao quizzes;

    public MemberAdministrationService(QuizUserDao users, QuizDao quizzes) {
        this.users = users;
        this.quizzes = quizzes;
    }

    @Transactional
    public Suspension suspend(String actor, String target, String takeover) {
        var change = apply(actor, target, takeover, Action.SUSPEND);
        return new Suspension(change.account(), true, change.takeoverAccount(), change.transferredQuizCount());
    }

    @Transactional
    public Demotion demote(String actor, String target, String takeover) {
        var change = apply(actor, target, takeover, Action.DEMOTE);
        return new Demotion(change.account(), change.role(), change.takeoverAccount(), change.transferredQuizCount());
    }

    @Transactional
    public Restoration restoreAccess(String actor, String requestedTarget) {
        String targetAccount = requireAccount(requestedTarget);
        var target = requireMember(lockAuthorizedAccounts(actor, List.of(actor, targetAccount)), targetAccount);
        if (!target.isSuspended()) {
            throw new Rejected(Rejection.NOT_SUSPENDED);
        }
        target.restoreAccess(now());
        return new Restoration(targetAccount, target.role(), false);
    }

    @Transactional
    public QuizReturn returnQuiz(String actor, long quizId) {
        var state = quizzes.findReturnState(quizId).orElseThrow(() -> new Rejected(Rejection.QUIZ_NOT_FOUND));
        String recipient = state.getRecipient();
        var accounts = recipient == null ? List.of(actor) : List.of(actor, recipient);
        var locked = lockAuthorizedAccounts(actor, accounts);
        if (recipient == null) {
            throw new Rejected(Rejection.QUIZ_NOT_RETURNABLE);
        }
        var member = requireMember(locked, recipient);
        if (!member.isVerified() || member.isSuspended()
                || !("ADMIN".equals(member.role()) || "SUPER_ADMIN".equals(member.role()))) {
            throw new Rejected(Rejection.INELIGIBLE_RECIPIENT);
        }
        if (quizzes.returnManagement(quizId, recipient, state.getVersion(), now()) != 1) {
            throw new Rejected(Rejection.QUIZ_NOT_RETURNABLE);
        }
        return new QuizReturn(quizId, recipient, false);
    }

    private AccountChange apply(String actor, String requestedTarget, String requestedTakeover, Action action) {
        String targetAccount = requireAccount(requestedTarget);
        String takeoverAccount = requestedTakeover == null ? actor : requireAccount(requestedTakeover);
        Map<String, QuizUser> locked = lockAuthorizedAccounts(actor, List.of(actor, targetAccount, takeoverAccount));
        var target = requireMember(locked, targetAccount);
        if (action == Action.SUSPEND && target.isSuspended()) {
            throw new Rejected(Rejection.ALREADY_SUSPENDED);
        }
        if (action == Action.DEMOTE && !"ADMIN".equals(target.role())) {
            throw new Rejected(Rejection.NOT_ADMIN);
        }
        if (targetAccount.equals(takeoverAccount) || !canManage(locked.get(takeoverAccount))) {
            throw new Rejected(Rejection.INVALID_TAKEOVER);
        }

        // A separate, active SUPER_ADMIN remains available even when the target is a SUPER_ADMIN.
        var now = now();
        switch (action) {
            case SUSPEND -> target.suspend(now);
            case DEMOTE -> target.demoteToMember(now);
        }
        int count = quizzes.takeOverOwnedQuizzes(targetAccount, takeoverAccount, now, action == Action.SUSPEND);
        return new AccountChange(targetAccount, target.role(), takeoverAccount, count);
    }

    private Map<String, QuizUser> lockAuthorizedAccounts(String actor, List<String> accounts) {
        Map<String, QuizUser> locked = users.lockAccounts(accounts)
                .stream().collect(Collectors.toMap(QuizUser::account, Function.identity()));
        if (!canManage(locked.get(actor))) {
            throw new Rejected(Rejection.FORBIDDEN);
        }
        return locked;
    }

    private static String requireAccount(String account) {
        return AccountName.normalize(account).orElseThrow(() -> new Rejected(Rejection.INVALID_ACCOUNT));
    }

    private static QuizUser requireMember(Map<String, QuizUser> locked, String account) {
        var member = locked.get(account);
        if (member == null) {
            throw new Rejected(Rejection.MEMBER_NOT_FOUND);
        }
        return member;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }

    private static boolean canManage(QuizUser user) {
        return user != null && "SUPER_ADMIN".equals(user.role()) && user.isVerified() && !user.isSuspended();
    }

    public record Suspension(String account, boolean suspended, String takeoverAccount, int transferredQuizCount) {
    }

    public record Demotion(String account, String role, String takeoverAccount, int transferredQuizCount) {
    }

    public record Restoration(String account, String role, boolean suspended) {
    }

    public record QuizReturn(long quizId, String ownerAccount, boolean published) {
    }

    private record AccountChange(String account, String role, String takeoverAccount, int transferredQuizCount) {
    }

    private enum Action {
        SUSPEND, DEMOTE
    }

    public enum Rejection {
        INVALID_ACCOUNT, FORBIDDEN, MEMBER_NOT_FOUND, ALREADY_SUSPENDED, NOT_SUSPENDED, NOT_ADMIN, INVALID_TAKEOVER,
        QUIZ_NOT_FOUND, QUIZ_NOT_RETURNABLE, INELIGIBLE_RECIPIENT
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
