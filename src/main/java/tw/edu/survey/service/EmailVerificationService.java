package tw.edu.survey.service;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import tw.edu.survey.dao.EmailVerificationDao;
import tw.edu.survey.dao.EmailVerificationDao.Purpose;
import tw.edu.survey.mail.ResendVerificationMailer;

@Service
public class EmailVerificationService {
    private static final Logger LOG = LoggerFactory.getLogger(EmailVerificationService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final int COOLDOWN_SECONDS = 60;
    private static final int PASSWORD_RESET_MINUTES = 30;

    private final EmailVerificationDao dao;
    private final QuizUserService loginService;
    private final ResendVerificationMailer mailer;
    private final TransactionTemplate transactions;
    private final PasswordEncoder passwordEncoder;
    private final URI publicBaseUrl;

    public EmailVerificationService(EmailVerificationDao dao, QuizUserService loginService,
            ResendVerificationMailer mailer, PlatformTransactionManager transactionManager, PasswordEncoder passwordEncoder,
            @Value("${survey.verification.public-base-url:http://127.0.0.1:8080}") URI publicBaseUrl) {
        this.dao = dao;
        this.loginService = loginService;
        this.mailer = mailer;
        this.passwordEncoder = passwordEncoder;
        this.transactions = new TransactionTemplate(transactionManager);
        this.publicBaseUrl = validatePublicOrigin(publicBaseUrl);
    }

    public Delivery sendToNewMember(String account) {
        return deliver(account);
    }

    public void resend(String account, String password) {
        try {
            loginService.authenticate(account, password);
        } catch (LoginRejectedException failure) {
            // The login service checks the password before returning this reason.
            if (failure.reason() == LoginRejectedException.Reason.EMAIL_NOT_VERIFIED) {
                AccountName.normalize(account).ifPresent(this::deliver);
            }
        }
    }

    public Delivery requestEmailChange(String account, String targetEmail) {
        return deliver(Purpose.CHANGE_EMAIL, () -> prepareChange(account, targetEmail));
    }

    private Delivery deliver(String account) {
        return deliver(Purpose.VERIFY_EMAIL, () -> prepare(account));
    }

    public void requestPasswordReset(String email) {
        deliver(Purpose.RESET_PASSWORD, () -> preparePasswordReset(email));
    }

    private Delivery deliver(Purpose purpose, Supplier<PendingToken> prepareToken) {
        if (!mailer.isConfigured()) {
            return Delivery.NOT_CONFIGURED;
        }
        try {
            // Commit token issuance before calling the external provider.
            var pending = transactions.execute(status -> prepareToken.get());
            if (pending == null) {
                return Delivery.SKIPPED;
            }
            String page = purpose == Purpose.RESET_PASSWORD ? "/reset-password" : "/verify-email";
            String link = publicBaseUrl.resolve(page + "#token=" + pending.rawToken()).toASCIIString();
            boolean accepted = switch (purpose) {
                case VERIFY_EMAIL -> mailer.send(pending.email(), link);
                case CHANGE_EMAIL -> mailer.sendEmailChange(pending.email(), link);
                case RESET_PASSWORD -> mailer.sendPasswordReset(pending.email(), link, PASSWORD_RESET_MINUTES);
            };
            transactions.executeWithoutResult(status -> {
                dao.lockMember(pending.account());
                dao.finishDelivery(pending.account(), purpose, pending.id(), accepted, utcNow());
            });
            return accepted ? Delivery.SENT : Delivery.FAILED;
        } catch (DataAccessException | TransactionException failure) {
            LOG.warn("Could not record verification email delivery");
            return Delivery.FAILED;
        }
    }

    private PendingToken prepare(String account) {
        var member = dao.lockMember(account).orElse(null);
        LocalDateTime now = utcNow();
        if (member == null || member.verified() || member.suspended()
                || dao.hasRecentToken(member.account(), Purpose.VERIFY_EMAIL, now.minusSeconds(COOLDOWN_SECONDS))) {
            return null;
        }
        return issue(member.account(), Purpose.VERIFY_EMAIL, member.email(), now);
    }

    private PendingToken prepareChange(String account, String email) {
        var member = dao.lockMember(account)
                .filter(locked -> locked.account().equals(account) && locked.verified() && !locked.suspended())
                .orElseThrow(() -> new ChangeRejected(HttpStatus.FORBIDDEN, "帳號目前無法更換信箱"));
        if (dao.emailInUse(email)) {
            throw new ChangeRejected(HttpStatus.CONFLICT, "此信箱無法使用");
        }
        LocalDateTime now = utcNow();
        if (dao.hasRecentToken(account, Purpose.CHANGE_EMAIL, now.minusSeconds(COOLDOWN_SECONDS))) {
            throw new ChangeRejected(HttpStatus.TOO_MANY_REQUESTS, "請稍候再申請更換信箱");
        }
        return issue(member.account(), Purpose.CHANGE_EMAIL, email, now);
    }

    private PendingToken preparePasswordReset(String email) {
        var recipient = dao.findMemberByEmail(email).orElse(null);
        if (recipient == null) {
            return null;
        }
        var member = dao.lockMember(recipient.account()).orElse(null);
        LocalDateTime now = utcNow();
        if (member == null || !member.email().equals(recipient.email()) || !member.verified() || member.suspended()
                || dao.hasRecentToken(member.account(), Purpose.RESET_PASSWORD, now.minusSeconds(COOLDOWN_SECONDS))) {
            return null;
        }
        return issue(member.account(), Purpose.RESET_PASSWORD, member.email(), now);
    }

    private PendingToken issue(String account, Purpose purpose, String email, LocalDateTime now) {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        LocalDateTime expiresAt = purpose == Purpose.RESET_PASSWORD
                ? now.plusMinutes(PASSWORD_RESET_MINUTES) : now.plusHours(24);
        long id = dao.addToken(account, purpose, email, tokenHash(token), now, expiresAt);
        return new PendingToken(id, account, email, token);
    }

    @Transactional
    public Verification verify(String rawToken) {
        var redemption = lockUsableToken(rawToken);
        if (redemption == null || redemption.token().purpose() == Purpose.RESET_PASSWORD) {
            return Verification.INVALID;
        }
        var member = redemption.member();
        var token = redemption.token();
        String account = member.account();
        LocalDateTime now = redemption.checkedAt();
        if (token.purpose() == Purpose.VERIFY_EMAIL) {
            if (member.verified() || !token.email().equals(member.email())) {
                return Verification.INVALID;
            }
            dao.confirm(account, token.id(), now);
            return Verification.REGISTRATION_CONFIRMED;
        }
        if (!member.verified() || dao.emailInUse(token.email())) {
            return Verification.INVALID;
        }
        try {
            dao.confirmChange(account, token, now);
        } catch (DuplicateKeyException failure) {
            throw new ChangeRejected(HttpStatus.CONFLICT, "此信箱無法使用");
        }
        return Verification.EMAIL_CHANGED;
    }

    @Transactional
    public boolean resetPassword(String rawToken, String newPassword) {
        if (!PasswordPolicy.isValid(newPassword)) {
            return false;
        }
        var redemption = lockUsableToken(rawToken);
        if (redemption == null || redemption.token().purpose() != Purpose.RESET_PASSWORD
                || !redemption.token().createdAt().plusMinutes(PASSWORD_RESET_MINUTES).isAfter(redemption.checkedAt())
                || !redemption.member().verified() || !redemption.token().email().equals(redemption.member().email())) {
            return false;
        }
        String passwordHash = passwordEncoder.encode(newPassword);
        dao.resetPassword(redemption.member().account(), redemption.token().id(), passwordHash, redemption.checkedAt());
        return true;
    }

    private Redemption lockUsableToken(String rawToken) {
        if (rawToken == null || !TOKEN_FORMAT.matcher(rawToken).matches()) {
            return null;
        }
        byte[] hash = tokenHash(rawToken);
        var account = dao.findAccountForToken(hash).orElse(null);
        if (account == null) {
            return null;
        }
        // Use the same member-before-token locking order for issuance and redemption.
        var member = dao.lockMember(account).orElse(null);
        var token = dao.lockToken(hash).orElse(null);
        LocalDateTime now = utcNow();
        if (member == null || member.suspended() || token == null || !token.account().equals(member.account())
                || token.usedAt() != null || token.revokedAt() != null || !token.expiresAt().isAfter(now)) {
            return null;
        }
        return new Redemption(member, token, now);
    }

    private record Redemption(EmailVerificationDao.Member member, EmailVerificationDao.Token token,
            LocalDateTime checkedAt) {
    }

    private static URI validatePublicOrigin(URI uri) {
        String host = uri.getHost();
        boolean loopback = "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host);
        String path = uri.getPath();
        if (host == null || uri.getQuery() != null || uri.getFragment() != null || uri.getUserInfo() != null
                || (path != null && !path.isEmpty() && !"/".equals(path))
                || !("https".equalsIgnoreCase(uri.getScheme()) || loopback && "http".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalArgumentException("Set an HTTPS verification origin or a local HTTP loopback origin.");
        }
        return uri;
    }

    private static byte[] tokenHash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable.", unavailable);
        }
    }

    private static LocalDateTime utcNow() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public enum Verification {
        INVALID, REGISTRATION_CONFIRMED, EMAIL_CHANGED
    }

    public static final class ChangeRejected extends RuntimeException {
        private final HttpStatus status;

        private ChangeRejected(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    public enum Delivery {
        SENT, FAILED, NOT_CONFIGURED, SKIPPED
    }

    private record PendingToken(long id, String account, String email, String rawToken) {
        @Override
        public String toString() {
            return "PendingToken[redacted]";
        }
    }
}
