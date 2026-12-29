package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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

import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Transactional
class RegistrationApiMysqlTest {
    private static final String PASSWORD = "Register12345";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private DataSource dataSource;

    private final Set<String> fixtureAccounts = new LinkedHashSet<>();
    private JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @Test
    void createsAnUnverifiedMemberAndDoesNotTrustRoleOrStatusFromTheRequest() throws Exception {
        String account = newAccount();
        var body = payload(account, fixtureEmail(account));
        body.put("account", " " + account.toUpperCase(Locale.ROOT) + " ");
        body.put("role", "SUPER_ADMIN");
        body.put("isVerified", true);
        body.put("emailVerified", true);
        body.put("isSuspended", true);
        body.put("authVersion", 99);

        Instant startedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        register(body).andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.account").value(account))
                .andExpect(jsonPath("$.data.role").value("MEMBER"))
                .andExpect(jsonPath("$.data.emailVerified").value(false))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.token").doesNotExist());
        Instant finishedAt = Instant.now();

        var row = jdbc.queryForObject("""
                SELECT password, email, birth_date, role, is_verified, is_suspended, auth_version,
                       created_at, updated_at
                FROM quiz_user WHERE account = ?
                """, (rs, index) -> new RegisteredRow(rs.getString("password"), rs.getString("email"),
                        rs.getObject("birth_date", LocalDate.class), rs.getString("role"),
                        rs.getBoolean("is_verified"), rs.getBoolean("is_suspended"),
                        rs.getInt("auth_version"), rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject("updated_at", LocalDateTime.class)), account);
        assertThat(row).isNotNull();
        assertThat(passwordEncoder.matches(PASSWORD, row.passwordHash())).isTrue();
        assertThat(row.email()).isEqualTo(fixtureEmail(account));
        assertThat(row.birthDate()).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(row.role()).isEqualTo("MEMBER");
        assertThat(row.verified()).isFalse();
        assertThat(row.suspended()).isFalse();
        assertThat(row.authVersion()).isZero();
        assertThat(row.createdAt()).isEqualTo(row.updatedAt());
        assertThat(row.createdAt().toInstant(ZoneOffset.UTC)).isBetween(startedAt, finishedAt);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_token WHERE user_account = ?",
                Integer.class, account)).isZero();

        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("account", account, "password", PASSWORD))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("請先完成信箱驗證"))
                .andExpect(jsonPath("$.data.token").doesNotExist());
    }

    @Test
    void acceptsMixedPasswordsAtBothLengthBoundaries() throws Exception {
        for (String password : new String[] {"Valid123", "FixturePassword1"}) {
            String account = newAccount();
            var body = payload(account, fixtureEmail(account));
            body.put("password", password);
            register(body).andExpect(status().isCreated());
        }
    }

    @Test
    void duplicateAccountCannotOverwriteExistingMember() throws Exception {
        String account = newAccount();
        String originalEmail = fixtureEmail(account);
        insertExistingMember(account, originalEmail);
        var body = payload(account.toUpperCase(Locale.ROOT), "other-" + originalEmail);

        register(body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("帳號或 Email 已被使用"));
        assertThat(jdbc.queryForObject("SELECT email FROM quiz_user WHERE account = ?", String.class, account))
                .isEqualTo(originalEmail);
        assertThat(jdbc.queryForObject("SELECT role FROM quiz_user WHERE account = ?", String.class, account))
                .isEqualTo("ADMIN");
        assertThat(jdbc.queryForObject("SELECT is_verified FROM quiz_user WHERE account = ?", Boolean.class, account))
                .isTrue();
    }

    @Test
    void duplicateEmailDoesNotCreateAnotherMember() throws Exception {
        String owner = newAccount();
        String email = fixtureEmail(owner);
        insertExistingMember(owner, email);
        String attemptedAccount = newAccount();

        register(payload(attemptedAccount, email.toUpperCase(Locale.ROOT)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("帳號或 Email 已被使用"));
        assertThat(countAccounts(attemptedAccount)).isZero();
        assertThat(countAccounts(owner)).isOne();
    }

    @Test
    void rejectsInvalidFieldsAndMissingOrFutureBirthDate() throws Exception {
        String account = newAccount();
        var body = payload(account, fixtureEmail(account));
        for (var invalid : Map.of("account", "member@example.invalid", "phone", "1234567890",
                "email", "invalid", "birthDate", LocalDate.now(ZoneId.of("Asia/Taipei")).plusDays(1).toString(),
                "password", "short-password").entrySet()) {
            var invalidBody = new LinkedHashMap<>(body);
            invalidBody.put(invalid.getKey(), invalid.getValue());
            register(invalidBody).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.success").value(false));
        }
        body.remove("birthDate");
        register(body).andExpect(status().isBadRequest());
        assertThat(countAccounts(account)).isZero();
    }

    @Test
    void rejectsOversizedPasswordWithoutWritingAnAccount() throws Exception {
        String account = newAccount();
        var body = payload(account, fixtureEmail(account));
        body.put("password", "Aa123456789012345");
        register(body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("密碼須為 8～16 碼，且須包含英文字母和數字"));
        assertThat(countAccounts(account)).isZero();
    }

    private ResultActions register(Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/register").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body)));
    }

    private static Map<String, Object> payload(String account, String email) {
        var body = new LinkedHashMap<String, Object>();
        body.put("account", account);
        body.put("password", PASSWORD);
        body.put("name", "Registration test");
        body.put("phone", "0912345678");
        body.put("email", email);
        body.put("birthDate", "2000-01-01");
        return body;
    }

    private void insertExistingMember(String account, String email) {
        jdbc.update("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date, role, is_verified, created_at, updated_at)
                VALUES (?, ?, 'Existing member', '0912345678', ?, '2000-01-01', 'ADMIN', 1,
                        UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, passwordEncoder.encode(PASSWORD), email);
    }

    private String newAccount() {
        String account = "reg_" + UUID.randomUUID().toString().replace("-", "");
        fixtureAccounts.add(account);
        return account;
    }

    private static String fixtureEmail(String account) {
        return account + "@example.invalid";
    }

    private int countAccounts(String account) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM quiz_user WHERE account = ?", Integer.class, account);
    }

    @AfterTransaction
    void verifiesThatFixturesWereRolledBack() {
        for (String account : fixtureAccounts) {
            assertThat(countAccounts(account)).isZero();
        }
    }

    private record RegisteredRow(String passwordHash, String email, LocalDate birthDate, String role,
            boolean verified, boolean suspended, int authVersion, LocalDateTime createdAt, LocalDateTime updatedAt) {
        @Override
        public String toString() {
            return "RegisteredRow[redacted]";
        }
    }
}
