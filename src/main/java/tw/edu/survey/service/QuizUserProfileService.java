package tw.edu.survey.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizUserDao;

@Service
public class QuizUserProfileService {
    private final QuizUserDao users;

    QuizUserProfileService(QuizUserDao users) {
        this.users = users;
    }

    @Transactional(readOnly = true)
    public ProfileDetails read(String account, int authVersion, String tokenId) {
        return users.findAuthenticatedAccount(account, authVersion, tokenId)
                .filter(user -> user.account().equals(account))
                .map(user -> new ProfileDetails(user.name(), user.phone(), user.birthDate(), user.email()))
                .orElseThrow(() -> new Rejected(HttpStatus.UNAUTHORIZED, "請重新登入"));
    }

    @Transactional
    public Profile update(String account, String name, String phone, LocalDate birthDate) {
        var user = users.lockAccount(account)
                .filter(candidate -> candidate.account().equals(account) && candidate.isVerified() && !candidate.isSuspended())
                .orElseThrow(() -> new Rejected(HttpStatus.FORBIDDEN, "帳號目前無法修改個人資料"));
        if (name == null && phone == null && birthDate == null) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "請提供至少一項要修改的個人資料");
        }
        if (name != null && name.isBlank()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "姓名不得空白");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (birthDate != null && !QuizUserBirthDate.isValid(birthDate, now)) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "請提供有效且不晚於今天的出生日期");
        }

        user.updateProfile(Objects.requireNonNullElse(name, user.name()), Objects.requireNonNullElse(phone, user.phone()),
                Objects.requireNonNullElse(birthDate, user.birthDate()), LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        return new Profile(user.account(), user.name(), user.phone(), user.birthDate(), now);
    }

    public record ProfileDetails(String name, String phone, LocalDate birthDate, String email) {
    }

    public record Profile(String account, String name, String phone, LocalDate birthDate, Instant updatedAt) {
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
