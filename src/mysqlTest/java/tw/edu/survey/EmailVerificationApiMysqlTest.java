package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Transactional
class EmailVerificationApiMysqlTest {
    private static final String PASSWORD = "Verify12345";
    private static final String MOCK_KEY = "fixture-resend-key";
    private static final String SENDER = "Survey Test <mail@example.invalid>";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger SEND_STATUS = new AtomicInteger(200);
    private static final CopyOnWriteArrayList<MailCall> MAIL = new CopyOnWriteArrayList<>();
    private static final HttpServer SERVER = startFakeResend();

    @DynamicPropertySource
    static void providerConfig(DynamicPropertyRegistry registry) {
        registry.add("survey.resend.enabled", () -> true);
        registry.add("survey.resend.api-key", () -> MOCK_KEY);
        registry.add("survey.resend.from", () -> SENDER);
        registry.add("survey.resend.send-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort() + "/emails");
        registry.add("survey.verification.public-base-url", () -> "http://127.0.0.1:8080");
    }

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JwtIssuer jwtIssuer;

    @Autowired
    @Qualifier("passwordResetDeliveryExecutor")
    private ThreadPoolTaskExecutor passwordResetDeliveryExecutor;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private String account;

    @BeforeEach
    void setUp() {
        MAIL.clear();
        SEND_STATUS.set(200);
        jdbc = new JdbcTemplate(dataSource);
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
        account = "verify_" + UUID.randomUUID().toString().replace("-", "");
    }

    @AfterAll
    static void stopFakeResend() {
        SERVER.stop(0);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void sendsAHashedOneTimeLinkAndEnablesLoginOnlyAfterConfirmation() throws Exception {
        register("SENT");
        assertThat(MAIL).hasSize(1);
        var call = MAIL.getFirst();
        assertThat(call.method()).isEqualTo("POST");
        assertThat(call.authorization()).isEqualTo("Bearer " + MOCK_KEY);
        assertThat(call.body().path("from").asString()).isEqualTo(SENDER);
        assertThat(call.body().path("to").path(0).asString()).isEqualTo(email());

        String token = sentToken(0);
        var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        assertThat(jdbc.queryForObject("SELECT HEX(token_hash) FROM user_token WHERE user_account = ?",
                String.class, account)).isEqualTo(HexFormat.of().withUpperCase().formatHex(hash));
        assertThat(jdbc.queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND, created_at, expires_at)
                FROM user_token WHERE user_account = ? AND purpose = 'VERIFY_EMAIL'
                """, Long.class, account)).isEqualTo(86400L);

        mvc.perform(get("/verify-email")).andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("confirm-verification")));
        mvc.perform(get("/verify-email.js")).andExpect(status().isOk());
        assertThat(verified()).isFalse();
        login().andExpect(status().isForbidden());

        verify(token).andExpect(status().isOk()).andExpect(jsonPath("$.data.token").doesNotExist());
        assertThat(verified()).isTrue();
        login().andExpect(status().isOk()).andExpect(jsonPath("$.data.token").isNotEmpty());
        verify(token).andExpect(status().isBadRequest());
    }

    @Test
    void refusesExpiredLinksAndLinksForAnOutdatedEmailAddress() throws Exception {
        register("SENT");
        String token = sentToken(0);
        jdbc.update("""
                UPDATE user_token SET created_at = UTC_TIMESTAMP(3) - INTERVAL 25 HOUR,
                    expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE user_account = ?
                """, account);
        verify(token).andExpect(status().isBadRequest());
        verify(".".repeat(43)).andExpect(status().isBadRequest());

        jdbc.update("UPDATE user_token SET expires_at = UTC_TIMESTAMP(3) + INTERVAL 1 HOUR WHERE user_account = ?",
                account);
        jdbc.update("UPDATE quiz_user SET email = ? WHERE account = ?", "changed-" + email(), account);
        verify(token).andExpect(status().isBadRequest());
        assertThat(verified()).isFalse();
    }

    @Test
    void rejectsResendWithWrongCredentialsAndWaitsSixtySecondsAfterDelivery() throws Exception {
        register("SENT");

        resend(account, "wrong password").andExpect(status().isAccepted());
        resend("unknown_" + account.substring(7), PASSWORD).andExpect(status().isAccepted());
        resend(account, PASSWORD).andExpect(status().isAccepted());

        assertThat(MAIL).hasSize(1);
        assertThat(countTokens()).isOne();
    }

    @Test
    void successfulResendReplacesPreviouslyIssuedLinks() throws Exception {
        register("SENT");
        String old = sentToken(0);
        passCooldown();
        resend(account, PASSWORD).andExpect(status().isAccepted());

        assertThat(MAIL).hasSize(2);
        verify(old).andExpect(status().isBadRequest());
        verify(sentToken(1)).andExpect(status().isOk());
        assertThat(verified()).isTrue();
    }

    @Test
    void failedResendRevokesOnlyTheNewLink() throws Exception {
        register("SENT");
        passCooldown();
        SEND_STATUS.set(503);

        resend(account, PASSWORD).andExpect(status().isAccepted());
        assertThat(MAIL).hasSize(2);
        verify(sentToken(1)).andExpect(status().isBadRequest());
        verify(sentToken(0)).andExpect(status().isOk());
    }

    @Test
    void registrationSurvivesProviderFailureAndCanRecoverThroughResend() throws Exception {
        SEND_STATUS.set(503);
        register("FAILED");
        assertThat(verified()).isFalse();
        assertThat(countTokens()).isOne();
        verify(sentToken(0)).andExpect(status().isBadRequest());

        passCooldown();
        SEND_STATUS.set(200);
        resend(account, PASSWORD).andExpect(status().isAccepted());
        verify(sentToken(1)).andExpect(status().isOk());

        passCooldown();
        resend(account, PASSWORD).andExpect(status().isAccepted());
        assertThat(MAIL).hasSize(2);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void emailChangeSendsToTheNewAddressAndUpdatesOnlyAfterOneTimeVerification() throws Exception {
        seedVerifiedMember(account, email());
        String target = "new-" + email();
        String session = bearer(account);
        changeEmail(session, Map.of("newEmail", " " + target + " ")).andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.verificationDelivery").value("SENT"));

        assertThat(MAIL).hasSize(1);
        var mail = MAIL.getFirst();
        assertThat(mail.authorization()).isEqualTo("Bearer " + MOCK_KEY);
        assertThat(mail.body().path("to").size()).isEqualTo(1);
        assertThat(mail.body().path("to").path(0).asString()).isEqualTo(target);
        assertThat(mail.body().path("subject").asString()).contains("更換信箱");
        String token = sentToken(0);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        assertThat(jdbc.queryForObject("""
                SELECT HEX(token_hash) FROM user_token
                WHERE user_account = ? AND purpose = 'CHANGE_EMAIL' AND target_email = ?
                """, String.class, account, target)).isEqualTo(HexFormat.of().withUpperCase().formatHex(hash));
        assertThat(jdbc.queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND, created_at, expires_at)
                FROM user_token WHERE user_account = ? AND purpose = 'CHANGE_EMAIL'
                """, Long.class, account)).isEqualTo(86_400L);
        assertThat(storedEmail(account)).isEqualTo(email());

        verify(token).andExpect(status().isOk()).andExpect(jsonPath("$.message").value("更換信箱完成"));
        assertThat(storedEmail(account)).isEqualTo(target);
        assertThat(verified()).isTrue();
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.account").value(account));
        verify(token).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_token WHERE user_account = ? AND purpose = 'CHANGE_EMAIL'
                    AND used_at IS NOT NULL
                """, Integer.class, account)).isEqualTo(1);
    }

    @Test
    void emailChangeUsesTheAuthenticatedAccountAndRejectsUnavailableAddresses() throws Exception {
        seedVerifiedMember(account, email());
        String other = "other_" + account.substring(7);
        String otherEmail = other + "@example.invalid";
        seedVerifiedMember(other, otherEmail);
        String unverified = "unverified_" + account.substring(7);
        seedVerifiedMember(unverified, unverified + "@example.invalid");
        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", unverified);
        String session = bearer(account);
        String target = "wanted-" + email();

        postJson("/api/me/email-change", Map.of("newEmail", target)).andExpect(status().isUnauthorized());
        changeEmail("invalid", Map.of("newEmail", target)).andExpect(status().isUnauthorized());
        changeEmail(bearer(unverified), Map.of("newEmail", target)).andExpect(status().isUnauthorized());
        changeEmail(session, Map.of("newEmail", "invalid")).andExpect(status().isBadRequest());
        changeEmail(session, Map.of("newEmail", email())).andExpect(status().isConflict());
        changeEmail(session, Map.of("newEmail", otherEmail)).andExpect(status().isConflict());
        assertThat(MAIL).isEmpty();

        changeEmail(session, Map.of("account", other, "userAccount", other, "newEmail", target))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.verificationDelivery").value("SENT"));
        assertThat(storedEmail(account)).isEqualTo(email());
        assertThat(storedEmail(other)).isEqualTo(otherEmail);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_token WHERE user_account = ?", Integer.class, other))
                .isZero();
        verify(sentToken(0)).andExpect(status().isOk());
        assertThat(storedEmail(account)).isEqualTo(target);
        assertThat(storedEmail(other)).isEqualTo(otherEmail);
    }

    @Test
    void emailChangeRejectsExpiredAndReplacedLinksAndChecksAddressAgainAtVerification() throws Exception {
        seedVerifiedMember(account, email());
        String session = bearer(account);
        String first = "expired-" + email();
        String second = "previous-" + email();
        String third = "latest-" + email();
        changeEmail(session, Map.of("newEmail", first)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.verificationDelivery").value("SENT"));
        changeEmail(session, Map.of("newEmail", first)).andExpect(status().isTooManyRequests());
        jdbc.update("""
                UPDATE user_token SET created_at = UTC_TIMESTAMP(3) - INTERVAL 25 HOUR,
                    expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR
                WHERE user_account = ? AND purpose = 'CHANGE_EMAIL'
                """, account);
        verify(sentToken(0)).andExpect(status().isBadRequest());

        changeEmail(session, Map.of("newEmail", second)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.verificationDelivery").value("SENT"));
        passCooldown();
        changeEmail(session, Map.of("newEmail", third)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.verificationDelivery").value("SENT"));
        verify(sentToken(1)).andExpect(status().isBadRequest());

        String other = "other_" + account.substring(7);
        seedVerifiedMember(other, third);
        verify(sentToken(2)).andExpect(status().isBadRequest());
        assertThat(storedEmail(account)).isEqualTo(email());
        assertThat(storedEmail(other)).isEqualTo(third);
    }

    @Test
    void emailChangeProviderFailurePreservesTheOriginalEmailSnapshotsAndPreviousLink() throws Exception {
        seedVerifiedMember(account, email());
        String session = bearer(account);
        String shareCode = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO quiz (title, description, start_date, end_date, created_by, owner_account, share_code,
                                  version, created_at, updated_at)
                VALUES ('歷史問卷', '測試用', '2024-01-01', '2024-02-01', ?, ?, ?, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account, shareCode);
        long quiz = jdbc.queryForObject("SELECT id FROM quiz WHERE share_code = ?", Long.class, shareCode);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '舊姓名', '0912345678', ?, 23, UTC_TIMESTAMP(3))
                """, quiz, account, email());
        String snapshotsSql = "SELECT * FROM quiz_submission WHERE quiz_id = ? AND user_account = ?";
        var initialSnapshot = jdbc.queryForMap(snapshotsSql, quiz, account);
        String firstTarget = "first-" + email();
        String failedTarget = "failed-" + email();
        changeEmail(session, Map.of("newEmail", firstTarget)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.verificationDelivery").value("SENT"));
        passCooldown();

        SEND_STATUS.set(503);
        changeEmail(session, Map.of("newEmail", failedTarget)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.verificationDelivery").value("FAILED"));
        assertThat(MAIL).hasSize(2);
        assertThat(MAIL.get(1).body().path("to").path(0).asString()).isEqualTo(failedTarget);
        verify(sentToken(1)).andExpect(status().isBadRequest());
        assertThat(storedEmail(account)).isEqualTo(email());
        assertThat(jdbc.queryForMap(snapshotsSql, quiz, account)).isEqualTo(initialSnapshot);

        verify(sentToken(0)).andExpect(status().isOk());
        assertThat(storedEmail(account)).isEqualTo(firstTarget);
        assertThat(jdbc.queryForMap(snapshotsSql, quiz, account)).isEqualTo(initialSnapshot);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void passwordResetUsesTheVerifiedEmailAndInvalidatesEveryOldLoginAfterOneUse() throws Exception {
        register("SENT");
        verify(sentToken(0)).andExpect(status().isOk());
        String oldJwt = loginToken(PASSWORD);
        String anotherOldJwt = loginToken(PASSWORD);
        me(oldJwt).andExpect(status().isOk());

        forgotPasswordAndWait(Map.of("email", " " + email() + " ", "account", "ignored"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        assertThat(MAIL).hasSize(2);
        var call = MAIL.get(1);
        assertThat(call.method()).isEqualTo("POST");
        assertThat(call.authorization()).isEqualTo("Bearer " + MOCK_KEY);
        assertThat(call.body().path("to").size()).isEqualTo(1);
        assertThat(call.body().path("to").path(0).asString()).isEqualTo(email());
        assertThat(call.body().path("subject").asString()).contains("重設密碼");
        assertThat(call.body().path("text").asString()).contains("30 分鐘");

        String token = sentToken(1, "/reset-password");
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        assertThat(jdbc.queryForObject("""
                SELECT HEX(token_hash) FROM user_token WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                """, String.class, account)).isEqualTo(HexFormat.of().withUpperCase().formatHex(hash));
        assertThat(jdbc.queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND, created_at, expires_at)
                FROM user_token WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                """, Long.class, account)).isEqualTo(1800L);

        mvc.perform(get("/reset-password")).andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().string(containsString("reset-form")));
        mvc.perform(get("/reset-password.js")).andExpect(status().isOk());

        verify(token).andExpect(status().isBadRequest());
        resetPassword(token, "abcdefgh").andExpect(status().isBadRequest());
        assertThat(resetVersion()).isZero();
        assertThat(usedResetTokens()).isZero();
        me(oldJwt).andExpect(status().isOk());

        resetPassword(token, "NewPass123").andExpect(status().isOk());
        resetPassword(token, "OtherPass123").andExpect(status().isBadRequest());
        assertThat(resetVersion()).isEqualTo(1);
        assertThat(usedResetTokens()).isEqualTo(1);
        assertThat(storedEmail(account)).isEqualTo(email());
        login().andExpect(status().isUnauthorized());
        me(oldJwt).andExpect(status().isUnauthorized());
        me(anotherOldJwt).andExpect(status().isUnauthorized());
        me(loginToken("NewPass123")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @CsvSource({"-1, 200", "0, 400", "1, 400"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void passwordResetHonorsTheExactThirtyMinuteBoundary(long offsetMillis, int expectedStatus) throws Exception {
        seedVerifiedMember(account, email());
        forgotPasswordAndWait(Map.of("email", email()));
        String token = sentToken(0, "/reset-password");
        LocalDateTime createdAt = jdbc.queryForObject("""
                SELECT created_at FROM user_token WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                """, LocalDateTime.class, account);
        LocalDateTime expiresAt = jdbc.queryForObject("""
                SELECT expires_at FROM user_token WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                """, LocalDateTime.class, account);
        assertThat(expiresAt).isEqualTo(createdAt.plusMinutes(30));

        LocalDateTime now = expiresAt.plusNanos(offsetMillis * 1_000_000);
        try (var clock = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS)) {
            clock.when(() -> LocalDateTime.now(ZoneOffset.UTC)).thenReturn(now);
            resetPassword(token, "NewPass123").andExpect(status().is(expectedStatus));
        }

        int expectedChanges = expectedStatus == 200 ? 1 : 0;
        assertThat(usedResetTokens()).isEqualTo(expectedChanges);
        assertThat(resetVersion()).isEqualTo(expectedChanges);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void passwordResetRejectsExpiredAndReplacedLinksWithoutChangingLogin() throws Exception {
        register("SENT");
        verify(sentToken(0)).andExpect(status().isOk());
        String oldJwt = loginToken(PASSWORD);

        forgotPasswordAndWait(Map.of("email", email()));
        String expired = sentToken(1, "/reset-password");
        jdbc.update("""
                UPDATE user_token SET created_at = UTC_TIMESTAMP(3) - INTERVAL 25 HOUR,
                    expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR
                WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                """, account);
        resetPassword(expired, "NewPass123").andExpect(status().isBadRequest());

        // A previously issued link can still have the old 24-hour expiry stored.
        jdbc.update("""
                UPDATE user_token SET created_at = UTC_TIMESTAMP(3) - INTERVAL 31 MINUTE,
                    expires_at = UTC_TIMESTAMP(3) - INTERVAL 31 MINUTE + INTERVAL 24 HOUR
                WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                """, account);
        resetPassword(expired, "NewPass123").andExpect(status().isBadRequest());

        forgotPasswordAndWait(Map.of("email", email()));
        String replaced = sentToken(2, "/reset-password");
        passCooldown();
        forgotPasswordAndWait(Map.of("email", email()));
        String current = sentToken(3, "/reset-password");

        resetPassword(replaced, "NewPass123").andExpect(status().isBadRequest());
        assertThat(resetVersion()).isZero();
        assertThat(usedResetTokens()).isZero();
        login().andExpect(status().isOk());
        me(oldJwt).andExpect(status().isOk());

        resetPassword(current, "NewPass123").andExpect(status().isOk());
        assertThat(usedResetTokens()).isEqualTo(1);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void forgotPasswordUsesTheSameAcceptanceResponseAndDoesNotMailIneligibleAccounts() throws Exception {
        register("SENT");
        String registrationToken = sentToken(0);
        resetPassword(registrationToken, "NewPass123").andExpect(status().isBadRequest());
        String unverifiedResponse = forgotPasswordAndWait(Map.of("email", email()))
                .andReturn().getResponse().getContentAsString();
        String missingResponse = forgotPasswordAndWait(Map.of("email", "missing-" + email()))
                .andReturn().getResponse().getContentAsString();

        verify(registrationToken).andExpect(status().isOk());
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", account);
        String suspendedResponse = forgotPasswordAndWait(Map.of("email", email()))
                .andReturn().getResponse().getContentAsString();
        assertThat(MAIL).hasSize(1);

        jdbc.update("UPDATE quiz_user SET is_suspended = 0 WHERE account = ?", account);
        String eligibleResponse = forgotPasswordAndWait(Map.of("email", email()))
                .andReturn().getResponse().getContentAsString();
        String cooldownResponse = forgotPasswordAndWait(Map.of("email", email()))
                .andReturn().getResponse().getContentAsString();
        assertThat(MAIL).hasSize(2);
        assertThat(eligibleResponse).isEqualTo(unverifiedResponse).isEqualTo(missingResponse)
                .isEqualTo(suspendedResponse).isEqualTo(cooldownResponse);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void passwordResetMailFailureLeavesThePasswordAndThePreviousLinkUsable() throws Exception {
        register("SENT");
        verify(sentToken(0)).andExpect(status().isOk());
        String oldJwt = loginToken(PASSWORD);
        forgotPasswordAndWait(Map.of("email", email()));
        String previous = sentToken(1, "/reset-password");
        passCooldown();
        SEND_STATUS.set(503);
        forgotPasswordAndWait(Map.of("email", email()));
        String failed = sentToken(2, "/reset-password");

        resetPassword(failed, "NewPass123").andExpect(status().isBadRequest());
        assertThat(resetVersion()).isZero();
        assertThat(usedResetTokens()).isZero();
        login().andExpect(status().isOk());
        me(oldJwt).andExpect(status().isOk());

        resetPassword(previous, "NewPass123").andExpect(status().isOk());
        assertThat(usedResetTokens()).isEqualTo(1);
    }

    private ResultActions forgotPasswordAndWait(Map<String, ?> body) throws Exception {
        var pool = passwordResetDeliveryExecutor.getThreadPoolExecutor();
        long previousCompleted = pool.getCompletedTaskCount();
        var result = postJson("/api/forgot-password", body).andExpect(status().isAccepted());
        // Wait for the real delivery task, including its final MySQL write, before inspecting mail or tokens.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (pool.getCompletedTaskCount() <= previousCompleted && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(pool.getCompletedTaskCount()).isGreaterThan(previousCompleted);
        return result;
    }

    private ResultActions resetPassword(String token, String password) throws Exception {
        return postJson("/api/reset-password", Map.of("token", token, "newPassword", password));
    }

    private String loginToken(String password) throws Exception {
        var response = postJson("/api/login", Map.of("account", account, "password", password))
                .andExpect(status().isOk()).andReturn().getResponse();
        String token = JSON.readTree(response.getContentAsString()).path("data").path("token").asString();
        assertThat(token).isNotBlank();
        return token;
    }

    private ResultActions me(String token) throws Exception {
        return mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private int resetVersion() {
        return jdbc.queryForObject("SELECT auth_version FROM quiz_user WHERE account = ?", Integer.class, account);
    }

    private int usedResetTokens() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_token WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                    AND used_at IS NOT NULL
                """, Integer.class, account);
    }

    private ResultActions changeEmail(String token, Map<String, ?> body) throws Exception {
        return mvc.perform(post("/api/me/email-change").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)));
    }

    private void seedVerifiedMember(String username, String emailAddress) {
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '信箱測試', '0912345678', ?, '2000-01-01', 'MEMBER', 1, 0, 0,
                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, username, emailAddress);
    }

    private String bearer(String username) {
        return jwtIssuer.issue(new AuthenticatedUser(username, "MEMBER", 0)).value();
    }

    private String storedEmail(String username) {
        return jdbc.queryForObject("SELECT email FROM quiz_user WHERE account = ?", String.class, username);
    }

    private void register(String expectedDelivery) throws Exception {
        postJson("/api/register", Map.of("account", account, "password", PASSWORD, "name", "Verification test",
                "phone", "0912345678", "email", email(), "birthDate", "2000-01-01"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.emailVerified").value(false))
                .andExpect(jsonPath("$.data.verificationDelivery").value(expectedDelivery));
    }

    private ResultActions resend(String requestedAccount, String password) throws Exception {
        return postJson("/api/resend-verification", Map.of("account", requestedAccount, "password", password));
    }

    private ResultActions login() throws Exception {
        return postJson("/api/login", Map.of("account", account, "password", PASSWORD));
    }

    private ResultActions verify(String token) throws Exception {
        return postJson("/api/verify", Map.of("token", token));
    }

    private ResultActions postJson(String path, Map<String, ?> body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)));
    }

    private static String sentToken(int mailIndex) {
        return sentToken(mailIndex, "/verify-email");
    }

    private static String sentToken(int mailIndex, String page) {
        String text = MAIL.get(mailIndex).body().path("text").asString();
        String marker = "http://127.0.0.1:8080" + page + "#token=";
        int index = text.indexOf(marker);
        assertThat(index).isNotNegative();
        return text.substring(index + marker.length()).lines().findFirst().orElseThrow();
    }

    private boolean verified() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT is_verified FROM quiz_user WHERE account = ?",
                Boolean.class, account));
    }

    private int countTokens() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM user_token WHERE user_account = ?", Integer.class, account);
    }

    private String email() {
        return account + "@example.invalid";
    }

    private void passCooldown() {
        jdbc.update("""
                UPDATE user_token
                SET created_at = LEAST(created_at, UTC_TIMESTAMP(3) - INTERVAL 61 SECOND)
                WHERE user_account = ?
                """,
                account);
    }

    @AfterEach
    void removesTheFixturesFromTheSeparateRequestTransactions() {
        if (!TestTransaction.isActive() && account != null) {
            jdbc.update("DELETE FROM user_token WHERE user_account = ?", account);
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
            confirmsTransactionRollback();
        }
    }

    @AfterTransaction
    void confirmsTransactionRollback() {
        assertThat(countTokens()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_user WHERE account = ?", Integer.class, account))
                .isZero();
    }

    private static HttpServer startFakeResend() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/emails", exchange -> {
                try (exchange) {
                    MAIL.add(new MailCall(exchange.getRequestMethod(), exchange.getRequestHeaders()
                            .getFirst("Authorization"), JSON.readTree(exchange.getRequestBody().readAllBytes())));
                    int status = SEND_STATUS.get();
                    byte[] response = (status == 200 ? "{\"id\":\"fixture-id\"}" : "{\"message\":\"fixture error\"}")
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private record MailCall(String method, String authorization, JsonNode body) {
        @Override
        public String toString() {
            return "MailCall[redacted]";
        }
    }
}
