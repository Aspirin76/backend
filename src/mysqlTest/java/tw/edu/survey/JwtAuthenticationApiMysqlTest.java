package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import javax.crypto.SecretKey;

import com.jayway.jsonpath.JsonPath;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import tw.edu.survey.dao.JwtRevocationDao;
import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Transactional
class JwtAuthenticationApiMysqlTest {
    private static final String ACCOUNT_ROLE = "MEMBER";
    private static final int AUTH_VERSION = 5;

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JwtIssuer jwtIssuer;
    @Autowired
    private JwtRevocationDao revocations;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Value("${SURVEY_JWT_SECRET_BASE64:${survey.jwt.secret-base64:}}")
    private String jwtSecret;

    private String account;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
        account = "jwt_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date, role,
                     is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', 'JWT test', '0900000000', ?, '2000-01-01', ?,
                        1, 0, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid", ACCOUNT_ROLE, AUTH_VERSION);
    }

    @Test
    void acceptsCurrentTokenWithoutCreatingASessionAndReadsRoleFromMysql() throws Exception {
        String token = issue(AUTH_VERSION);
        jdbc.update("UPDATE quiz_user SET role = 'ADMIN' WHERE account = ?", account);

        var response = access(token)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.account").value(account))
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.email").doesNotExist())
                .andExpect(jsonPath("$.data.authVersion").doesNotExist())
                .andReturn();

        assertThat(response.getRequest().getSession(false)).isNull();
        expectUnauthorized(mvc.perform(get("/api/me")));
    }

    @Test
    void rejectsMissingMalformedAndAmbiguousCredentials() throws Exception {
        expectUnauthorized(mvc.perform(get("/api/me")));
        expectUnauthorized(mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Basic fixture")));
        expectUnauthorized(access("invalid.jwt"));
        String header = "Bearer " + issue(AUTH_VERSION);
        expectUnauthorized(mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, header, header)));
    }

    @Test
    void rejectsTokenSignedWithADifferentKey() throws Exception {
        expectUnauthorized(access(signedToken(Jwts.SIG.HS256.key().build(), Instant.now())));
    }

    @Test
    void rejectsExpiredTokenWithAValidSignatureAndMatchingVersion() throws Exception {
        var key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtSecret.strip()));
        expectUnauthorized(access(signedToken(key, Instant.now().minus(Duration.ofDays(2)))));
    }

    @Test
    void rejectsStaleLoginVersionAndAcceptsACurrentVersion() throws Exception {
        String oldToken = issue(AUTH_VERSION);
        access(oldToken).andExpect(status().isOk());

        jdbc.update("UPDATE quiz_user SET auth_version = ? WHERE account = ?", AUTH_VERSION + 1, account);
        entityManager.clear();

        expectUnauthorized(access(oldToken));
        access(issue(AUTH_VERSION + 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(account));
    }

    @Test
    void rejectsCurrentTokenWhenAccountIsSuspendedUnverifiedOrMissing() throws Exception {
        String token = issue(AUTH_VERSION);

        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", account);
        expectUnauthorized(access(token));

        jdbc.update("UPDATE quiz_user SET is_suspended = 0, is_verified = 0 WHERE account = ?", account);
        entityManager.clear();
        expectUnauthorized(access(token));

        jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        entityManager.clear();
        expectUnauthorized(access(token));
    }

    @Test
    void logoutRevokesOnlyTheSubmittedTokenAndARealReloginWorks() throws Exception {
        String password = "Logout789";
        jdbc.update("UPDATE quiz_user SET password = ? WHERE account = ?", passwordEncoder.encode(password), account);
        String oldToken = login(password);
        String otherSession = login(password);
        var oldJwt = jwtIssuer.verify(oldToken).orElseThrow();

        access(oldToken).andExpect(status().isOk());
        mvc.perform(post("/api/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));

        expectUnauthorized(access(oldToken));
        expectUnauthorized(mvc.perform(post("/api/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken)));
        access(otherSession).andExpect(status().isOk());

        String newToken = login(password);
        assertThat(newToken).isNotEqualTo(oldToken);
        access(newToken).andExpect(status().isOk()).andExpect(jsonPath("$.data.account").value(account));
        expectUnauthorized(access(oldToken));

        var storedExpiry = jdbc.queryForObject("""
                SELECT expires_at FROM jwt_revocation WHERE jti = ? AND user_account = ?
                """, LocalDateTime.class, oldJwt.tokenId(), account);
        assertThat(storedExpiry).isEqualTo(LocalDateTime.ofInstant(oldJwt.expiresAt(), ZoneOffset.UTC));
        assertThat(revocationCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT auth_version FROM quiz_user WHERE account = ?", Integer.class, account))
                .isEqualTo(AUTH_VERSION);
    }

    @Test
    void logoutCleanupRemovesOnlyRevocationsAtOrBeforeTheExpiryCutoff() {
        Instant cutoff = Instant.parse("2001-01-01T00:00:00.500Z");
        LocalDateTime cutoffUtc = LocalDateTime.ofInstant(cutoff, ZoneOffset.UTC);
        String expired = UUID.randomUUID().toString();
        String exact = UUID.randomUUID().toString();
        String valid = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO jwt_revocation (jti, user_account, revoked_at, expires_at)
                VALUES (?, ?, ?, ?), (?, ?, ?, ?), (?, ?, ?, ?)
                """, expired, account, cutoffUtc.minusHours(1), cutoffUtc.minusNanos(1_000_000),
                exact, account, cutoffUtc.minusHours(1), cutoffUtc,
                valid, account, cutoffUtc.minusHours(1), cutoffUtc.plusNanos(1_000_000));

        assertThat(revocations.deleteExpired(cutoff)).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.queryForList("SELECT jti FROM jwt_revocation WHERE user_account = ?",
                String.class, account)).containsExactly(valid);
    }

    @Test
    void logoutRequiresAnAuthenticatedTokenAndDoesNotWriteForRejectedTokens() throws Exception {
        expectUnauthorized(mvc.perform(post("/api/logout")));
        expectUnauthorized(mvc.perform(post("/api/logout").header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt")));
        expectUnauthorized(mvc.perform(post("/api/logout")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(AUTH_VERSION - 1))));
        assertThat(revocationCount()).isZero();
        access(issue(AUTH_VERSION)).andExpect(status().isOk());
    }

    @ParameterizedTest
    @CsvSource({"MEMBER, 403, 403", "ADMIN, 204, 403", "SUPER_ADMIN, 204, 204"})
    void enforcesTheRoleMatrixForAuthenticatedAccounts(String role, int adminStatus, int superAdminStatus)
            throws Exception {
        jdbc.update("UPDATE quiz_user SET role = ? WHERE account = ?", role, account);
        String token = issue(AUTH_VERSION);
        String bearer = "Bearer " + token;

        access(token).andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value(role));
        expectRoleAccess("/api/admin/access", bearer, adminStatus);
        expectRoleAccess("/api/super-admin/access", bearer, superAdminStatus);
        mvc.perform(post("/api/logout").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        expectUnauthorized(mvc.perform(get("/api/admin/access").header(HttpHeaders.AUTHORIZATION, bearer)));
    }

    @Test
    void protectedRoleRoutesRequireValidAuthenticationBeforeCheckingPermissions() throws Exception {
        expectUnauthorized(mvc.perform(get("/api/admin/access")));
        expectUnauthorized(mvc.perform(get("/api/super-admin/access")
                .header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt")));
        expectUnauthorized(mvc.perform(get("/api/super-admin/access")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(AUTH_VERSION - 1))));
    }

    @Test
    void checksCurrentDatabaseRoleOnEachRequest() throws Exception {
        jdbc.update("UPDATE quiz_user SET role = 'ADMIN' WHERE account = ?", account);
        String bearer = "Bearer " + issue(AUTH_VERSION);
        expectRoleAccess("/api/admin/access", bearer, 204);

        jdbc.update("UPDATE quiz_user SET role = 'MEMBER' WHERE account = ?", account);
        entityManager.clear();

        expectRoleAccess("/api/admin/access", bearer, 403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"MEMBER", "ADMIN", "SUPER_ADMIN"})
    void ownProfileReturnsOnlyTheSignedInAccountsFourFieldsEvenWithAnotherAccountInTheQuery(String role)
            throws Exception {
        String other = "jwt_other_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date, role,
                     is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '其他會員', '0923456789', ?, '2001-05-06', 'ADMIN',
                        1, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, other, other + "@example.invalid");
        jdbc.update("""
                UPDATE quiz_user SET role = ?, name = '本人姓名', phone = '0912345678', birth_date = '1998-02-03'
                WHERE account = ?
                """, role, account);
        String token = issue(AUTH_VERSION);

        var expected = Map.of("name", "本人姓名", "phone", "0912345678",
                "birthDate", "1998-02-03", "email", account + "@example.invalid");
        var plain = ownProfile(token).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(true)).andReturn();
        Map<String, String> plainData = JsonPath.read(plain.getResponse().getContentAsString(StandardCharsets.UTF_8),
                "$.data");
        assertThat(plainData).isEqualTo(expected);

        var withOtherAccount = mvc.perform(get("/api/me/profile")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .queryParam("account", other)
                .queryParam("userAccount", other)
                .queryParam("email", other + "@example.invalid"))
                .andExpect(status().isOk()).andReturn();
        Map<String, String> actual =
                JsonPath.read(withOtherAccount.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data");
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void ownProfileRejectsAnonymousMalformedAndExpiredCredentialsWithoutReturningProfileFields() throws Exception {
        expectProfileUnauthorized(mvc.perform(get("/api/me/profile")));
        expectProfileUnauthorized(ownProfile("invalid.jwt"));
        var key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtSecret.strip()));
        expectProfileUnauthorized(ownProfile(signedToken(key, Instant.now().minus(Duration.ofDays(2)))));
    }

    @Test
    void ownProfileRejectsRevokedOrStaleTokensAndAcceptsTheCurrentToken() throws Exception {
        String revoked = issue(AUTH_VERSION);
        String stale = issue(AUTH_VERSION);
        ownProfile(revoked).andExpect(status().isOk());
        ownProfile(stale).andExpect(status().isOk());

        mvc.perform(post("/api/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + revoked))
                .andExpect(status().isNoContent());
        expectProfileUnauthorized(ownProfile(revoked));
        ownProfile(stale).andExpect(status().isOk());

        jdbc.update("UPDATE quiz_user SET auth_version = ? WHERE account = ?", AUTH_VERSION + 1, account);
        entityManager.clear();
        expectProfileUnauthorized(ownProfile(stale));
        ownProfile(issue(AUTH_VERSION + 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(account + "@example.invalid"));
    }

    @Test
    void ownProfileRejectsSuspendedAndUnverifiedAccountsEvenWithASignedToken() throws Exception {
        String token = issue(AUTH_VERSION);
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", account);
        expectProfileUnauthorized(ownProfile(token));
        jdbc.update("UPDATE quiz_user SET is_suspended = 0, is_verified = 0 WHERE account = ?", account);
        entityManager.clear();
        expectProfileUnauthorized(ownProfile(token));
    }

    private ResultActions ownProfile(String token) throws Exception {
        return mvc.perform(get("/api/me/profile").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static void expectProfileUnauthorized(ResultActions response) throws Exception {
        expectUnauthorized(response);
        response.andExpect(jsonPath("$.data").doesNotExist());
    }

    private void expectRoleAccess(String path, String bearer, int expectedStatus) throws Exception {
        var response = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().is(expectedStatus))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        if (expectedStatus == 403) {
            response.andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE))
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.message").value("權限不足"));
        }
    }

    private String login(String password) throws Exception {
        String request = """
                {"account":"%s","password":"%s"}
                """.formatted(account, password);
        var login = mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andReturn();
        return JsonPath.read(login.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data.token");
    }

    private int revocationCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM jwt_revocation WHERE user_account = ?", Integer.class, account);
    }

    private String issue(int version) {
        return jwtIssuer.issue(new AuthenticatedUser(account, ACCOUNT_ROLE, version)).value();
    }

    private String signedToken(SecretKey key, Instant issuedAt) {
        return Jwts.builder()
                .issuer("dynamic-survey")
                .subject(account)
                .id(UUID.randomUUID().toString())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plus(Duration.ofHours(24))))
                .claim("authVersion", AUTH_VERSION)
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    private ResultActions access(String token) throws Exception {
        return mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static void expectUnauthorized(ResultActions response) throws Exception {
        response.andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("請重新登入"));
    }

    @AfterTransaction
    void verifiesFixtureWasRolledBack() {
        assertThat(revocationCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_user WHERE account = ?", Integer.class, account))
                .isZero();
    }
}
