package tw.edu.survey.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.QuizUser;

@Component
public class QuizManagementAccess {
    private final QuizDao quizzes;
    private final QuizUserDao users;

    QuizManagementAccess(QuizDao quizzes, QuizUserDao users) {
        this.quizzes = quizzes;
        this.users = users;
    }

    void requireManager(String account, long quizId) {
        var actor = requireAdministrator(account);
        String owner = quizzes.findOwnerAccount(quizId)
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到問卷"));
        if (!"SUPER_ADMIN".equals(actor.role()) && !owner.equals(actor.account())) {
            throw forbidden();
        }
    }

    QuizUser requireAdministrator(String account) {
        return users.findById(account)
                .filter(user -> user.account().equals(account) && user.isVerified() && !user.isSuspended()
                        && ("ADMIN".equals(user.role()) || "SUPER_ADMIN".equals(user.role())))
                .orElseThrow(QuizManagementAccess::forbidden);
    }

    private static Rejected forbidden() {
        return new Rejected(HttpStatus.FORBIDDEN, "權限不足");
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
