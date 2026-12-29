package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.sql.DataSource;

import com.jayway.jsonpath.JsonPath;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Transactional
class LoginApiMysqlTest {
    private static final String PASSWORD = "login-api-fixture-password";

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private DataSource dataSource;

    @Value("${SURVEY_JWT_SECRET_BASE64:${survey.jwt.secret-base64:}}")
    private String jwtSecret;

    private final List<String> fixtureAccounts = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @Test
    void signsATwentyFourHourTokenForTheAccount() throws Exception {
        String account = addUser(true, false);

        var result = login(" " + account.toUpperCase(Locale.ROOT) + " ", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.account").value(account))
                .andExpect(jsonPath("$.data.role").value("MEMBER"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(86400))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.email").doesNotExist())
                .andReturn();

        String token = JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data.token");
        var key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtSecret.strip()));
        var parsed = Jwts.parser().verifyWith(key).requireIssuer("dynamic-survey").build().parseSignedClaims(token);
        var claims = parsed.getPayload();
        assertThat(parsed.getHeader().getAlgorithm()).isEqualTo("HS256");
        assertThat(claims.getSubject()).isEqualTo(account);
        assertThat(claims.get("authVersion", Integer.class)).isEqualTo(3);
        assertThat(UUID.fromString(claims.getId())).isNotNull();
        assertThat(Duration.between(claims.getIssuedAt().toInstant(), claims.getExpiration().toInstant()))
                .isEqualTo(Duration.ofHours(24));
    }

    @Test
    void givesTheSameUnauthorizedResponseForWrongPasswordUnknownAccountAndEmail() throws Exception {
        String account = addUser(true, false);

        var wrong = rejectedCredentials(account, "wrong-fixture-password");
        var unknown = rejectedCredentials(newAccount(), PASSWORD);
        var email = rejectedCredentials(account + "@example.invalid", PASSWORD);

        assertThat(wrong).isEqualTo(unknown).isEqualTo(email);
    }

    @Test
    void blocksUnverifiedAndSuspendedAccounts() throws Exception {
        login(addUser(false, false), PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("請先完成信箱驗證"))
                .andExpect(jsonPath("$.data.token").doesNotExist());

        login(addUser(true, true), PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("帳號已停權"))
                .andExpect(jsonPath("$.data.token").doesNotExist());
    }

    @Test
    void rejectsMalformedAndIncompleteRequests() throws Exception {
        for (String data : List.of("{", "{\"account\":\"member_21\"}", "{\"password\":\"fixture\"}")) {
            mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(data))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.message").value("請提供有效的帳號和密碼"))
                    .andExpect(jsonPath("$.data.token").doesNotExist());
        }
    }

    @Test
    void rejectsOversizedLoginFields() throws Exception {
        login("m".repeat(101), PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.token").doesNotExist());
        login("member_21", "m".repeat(1025))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.token").doesNotExist());
    }

    private String rejectedCredentials(String account, String password) throws Exception {
        return login(account, password)
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("帳號或密碼錯誤"))
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private ResultActions login(String account, String password) throws Exception {
        String body = "{\"account\":\"%s\",\"password\":\"%s\"}".formatted(account, password);
        return mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String addUser(boolean verified, boolean suspended) {
        String account = newAccount();
        fixtureAccounts.add(account);
        entityManager.createNativeQuery("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date,
                     is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES
                    (:account, :hash, 'Login API test', '0900000000', :email, '2000-01-01',
                     :verified, :suspended, 3, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """)
                .setParameter("account", account)
                .setParameter("hash", passwordEncoder.encode(PASSWORD))
                .setParameter("email", account + "@example.invalid")
                .setParameter("verified", verified ? 1 : 0)
                .setParameter("suspended", suspended ? 1 : 0)
                .executeUpdate();
        return account;
    }

    private static String newAccount() {
        return "api_" + UUID.randomUUID().toString().replace("-", "");
    }

    @AfterTransaction
    void verifiesThatFixturesWereRolledBack() throws SQLException {
        if (fixtureAccounts.isEmpty()) {
            return;
        }
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement("SELECT COUNT(*) FROM quiz_user WHERE account = ?")) {
            for (String account : fixtureAccounts) {
                statement.setString(1, account);
                try (var rows = statement.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isZero();
                }
            }
        }
    }
}
