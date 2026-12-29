package tw.edu.survey.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.EmailVerificationDao;
import tw.edu.survey.dao.QuizUserDao;

@Service
public class QuizUserPasswordService {
    private final QuizUserDao users;
    private final EmailVerificationDao verification;
    private final PasswordEncoder passwordEncoder;

    QuizUserPasswordService(QuizUserDao users, EmailVerificationDao verification, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.verification = verification;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public Result change(String account, int authVersion, String currentPassword, String newPassword) {
        if (!PasswordPolicy.isValid(newPassword)) {
            return Result.INVALID_NEW_PASSWORD;
        }
        var user = users.lockAccount(account).orElse(null);
        // Check the version again under the lock before replacing the credential.
        if (user == null || !user.account().equals(account) || !user.isVerified() || user.isSuspended()
                || user.authVersion() != authVersion) {
            return Result.SESSION_EXPIRED;
        }
        if (!passwordEncoder.matches(currentPassword, user.passwordHash())) {
            return Result.WRONG_PASSWORD;
        }
        String passwordHash = passwordEncoder.encode(newPassword);
        verification.changePassword(user.account(), passwordHash, LocalDateTime.now(ZoneOffset.UTC));
        return Result.CHANGED;
    }

    public enum Result {
        CHANGED, SESSION_EXPIRED, WRONG_PASSWORD, INVALID_NEW_PASSWORD
    }
}
