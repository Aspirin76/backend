package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class QuizUserPasswordApiMysqlTest {
    private static final String CURRENT = "Original123";
    private static final String NEW_PASSWORD = "Changed456";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private WebApplicationContext webContext;
    @Autowired
    private FilterChainProxy securityFilterChain;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> accounts = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @AfterEach
    void removeCommittedFixtures() {
        for (String account : accounts) {
            jdbc.update("DELETE FROM user_token WHERE user_account = ?", account);
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        }
    }

    @Test
    void rejectsAnonymousRequestsAndInvalidJwt() throws Exception {
        String account = addAccount("MEMBER", CURRENT);
        var body = values(CURRENT, NEW_PASSWORD);
        change(null, body).andExpect(status().isUnauthorized());
        change("invalid.jwt", body).andExpect(status().isUnauthorized());
        assertThat(version(account)).isZero();
        login(account, CURRENT).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"MEMBER", "ADMIN", "SUPER_ADMIN"})
    void changesOnlyTheSignedInAccountEvenWhenTheBodyNamesAnotherAccount(String role) throws Exception {
        String account = addAccount(role, CURRENT);
        String otherPassword = "OtherMember123";
        String other = addAccount("MEMBER", otherPassword);
        String jwt = token(account, CURRENT);
        String otherJwt = token(other, otherPassword);
        String otherHash = storedHash(other);

        change(jwt, Map.of("account", other, "userAccount", other,
                "currentPassword", otherPassword, "newPassword", NEW_PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("原密碼不正確"));
        assertThat(version(account)).isZero();

        change(jwt, Map.of("account", other, "userAccount", other,
                "currentPassword", CURRENT, "newPassword", NEW_PASSWORD))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(true));

        assertThat(version(account)).isEqualTo(1);
        assertThat(version(other)).isZero();
        assertThat(storedHash(other)).isEqualTo(otherHash);
        login(other, otherPassword).andExpect(status().isOk());
        me(otherJwt).andExpect(status().isOk()).andExpect(jsonPath("$.data.account").value(other));
        me(token(account, NEW_PASSWORD)).andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value(role));
    }

    @Test
    void rejectsWrongOriginalAndPasswordsOutsideTheRequiredFormatWithoutMakingChanges() throws Exception {
        String account = addAccount("MEMBER", CURRENT);
        String jwt = token(account, CURRENT);
        String originalHash = storedHash(account);

        change(jwt, values("WrongPass123", NEW_PASSWORD)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("原密碼不正確"));
        for (String invalid : List.of("Abc1234", "Abcdefghijk123456", "abcdefgh", "12345678", "Password!1", "Pass word1")) {
            change(jwt, values(CURRENT, invalid)).andExpect(status().isBadRequest());
        }
        change(jwt, Map.of("newPassword", NEW_PASSWORD)).andExpect(status().isBadRequest());
        change(jwt, Map.of("currentPassword", CURRENT)).andExpect(status().isBadRequest());

        assertThat(version(account)).isZero();
        assertThat(storedHash(account)).isEqualTo(originalHash);
        login(account, CURRENT).andExpect(status().isOk());
        me(jwt).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Abc12345", "Abcdefghij123456"})
    void acceptsBothLengthBoundariesAndImmediatelyInvalidatesOldLogins(String replacement) throws Exception {
        String account = addAccount("MEMBER", CURRENT);
        String oldJwt = token(account, CURRENT);
        String oldOtherSession = token(account, CURRENT);
        me(oldJwt).andExpect(status().isOk());
        me(oldOtherSession).andExpect(status().isOk());
        jdbc.update("""
                INSERT INTO user_token (user_account, purpose, target_email, token_hash, created_at, expires_at)
                VALUES (?, 'RESET_PASSWORD', ?, RANDOM_BYTES(32), UTC_TIMESTAMP(3),
                    UTC_TIMESTAMP(3) + INTERVAL 1 HOUR)
                """, account, account + "@example.invalid");

        change(oldJwt, values(CURRENT, replacement)).andExpect(status().isOk());
        assertThat(version(account)).isEqualTo(1);
        assertThat(passwordEncoder.matches(replacement, storedHash(account))).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_token WHERE user_account = ? AND purpose = 'RESET_PASSWORD'
                    AND revoked_at IS NOT NULL AND used_at IS NULL
                """, Integer.class, account)).isEqualTo(1);

        login(account, CURRENT).andExpect(status().isUnauthorized());
        me(oldJwt).andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
        me(oldOtherSession).andExpect(status().isUnauthorized());
        change(oldJwt, values(replacement, NEW_PASSWORD)).andExpect(status().isUnauthorized());
        me(token(account, replacement)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(account));
    }

    private String addAccount(String role, String password) {
        String account = "pwchange_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date, role, is_verified,
                     is_suspended, auth_version, created_at, updated_at)
                VALUES (?, ?, 'Password change test', '0900000000', ?, '2000-01-01', ?, 1,
                        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, passwordEncoder.encode(password), account + "@example.invalid", role);
        accounts.add(account);
        return account;
    }

    private int version(String account) {
        return jdbc.queryForObject("SELECT auth_version FROM quiz_user WHERE account = ?", Integer.class, account);
    }

    private String storedHash(String account) {
        return jdbc.queryForObject("SELECT password FROM quiz_user WHERE account = ?", String.class, account);
    }

    private ResultActions login(String account, String password) throws Exception {
        return mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("account", account, "password", password))));
    }

    private String token(String account, String password) throws Exception {
        var response = login(account, password).andExpect(status().isOk()).andReturn().getResponse();
        String token = JSON.readTree(response.getContentAsString()).path("data").path("token").asString();
        assertThat(token).isNotBlank();
        return token;
    }

    private ResultActions me(String token) throws Exception {
        return mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions change(String token, Map<String, String> body) throws Exception {
        var request = patch("/api/me/password").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body));
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return mvc.perform(request);
    }

    private static Map<String, String> values(String current, String replacement) {
        return Map.of("currentPassword", current, "newPassword", replacement);
    }
}
