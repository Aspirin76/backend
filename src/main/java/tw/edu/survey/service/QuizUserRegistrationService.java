package tw.edu.survey.service;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizUserRegistrationDao;
import tw.edu.survey.entity.QuizUser;
import tw.edu.survey.service.RegistrationRejectedException.Reason;

@Service
public class QuizUserRegistrationService {
    private static final int MYSQL_DUPLICATE_ENTRY = 1062;

    private final QuizUserRegistrationDao registrationDao;
    private final PasswordEncoder passwordEncoder;

    public QuizUserRegistrationService(QuizUserRegistrationDao registrationDao, PasswordEncoder passwordEncoder) {
        this.registrationDao = registrationDao;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public RegisteredMember register(String account, String password, String name, String phone,
            String email, LocalDate birthDate) {
        String normalizedAccount = AccountName.normalize(account)
                .orElseThrow(() -> new RegistrationRejectedException(Reason.INVALID_ACCOUNT));

        if (!PasswordPolicy.isValid(password)) {
            throw new RegistrationRejectedException(Reason.INVALID_PASSWORD_FORMAT);
        }

        Instant now = Instant.now();
        if (!QuizUserBirthDate.isValid(birthDate, now)) {
            throw new RegistrationRejectedException(Reason.INVALID_BIRTH_DATE);
        }

        var newMember = QuizUser.newMember(normalizedAccount, passwordEncoder.encode(password),
                name, phone, email, birthDate, LocalDateTime.ofInstant(now, ZoneOffset.UTC));

        try {
            // The database enforces both unique fields, including concurrent signups.
            registrationDao.insert(newMember);
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql
                    && sql.getErrorCode() == MYSQL_DUPLICATE_ENTRY) {
                throw new RegistrationRejectedException(Reason.DUPLICATE_ACCOUNT_OR_EMAIL);
            }
            throw failure;
        }

        return new RegisteredMember(newMember.account(), newMember.role(), newMember.isVerified());
    }

    public record RegisteredMember(String account, String role, boolean emailVerified) {
    }
}
