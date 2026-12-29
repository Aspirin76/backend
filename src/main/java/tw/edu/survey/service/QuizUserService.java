package tw.edu.survey.service;

import java.util.UUID;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.service.LoginRejectedException.Reason;

@Service
public class QuizUserService {
    private final QuizUserDao quizUserDao;
    private final PasswordEncoder passwordEncoder;
    private final String missingAccountHash;

    public QuizUserService(QuizUserDao quizUserDao, PasswordEncoder passwordEncoder) {
        this.quizUserDao = quizUserDao;
        this.passwordEncoder = passwordEncoder;
        this.missingAccountHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    public AuthenticatedUser authenticate(String account, String password) {
        String normalizedAccount = AccountName.normalize(account)
                .orElseThrow(() -> new LoginRejectedException(Reason.INVALID_CREDENTIALS));
        if (password == null || password.isEmpty()) {
            throw new LoginRejectedException(Reason.INVALID_CREDENTIALS);
        }

        var user = quizUserDao.findById(normalizedAccount).orElse(null);
        // Run the password encoder for a valid-format account even when no row exists.
        String hashToCheck = user == null ? missingAccountHash : user.passwordHash();
        boolean passwordMatches = passwordEncoder.matches(password, hashToCheck);
        if (user == null || !passwordMatches) {
            throw new LoginRejectedException(Reason.INVALID_CREDENTIALS);
        }
        if (user.isSuspended()) {
            throw new LoginRejectedException(Reason.ACCOUNT_SUSPENDED);
        }
        if (!user.isVerified()) {
            throw new LoginRejectedException(Reason.EMAIL_NOT_VERIFIED);
        }

        return new AuthenticatedUser(user.account(), user.role(), user.authVersion());
    }

    public record AuthenticatedUser(String account, String role, int authVersion) {
    }
}
