package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.jayway.jsonpath.JsonPath;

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
import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class QuizCreationApiMysqlTest {
    private static final String PATH = "/api/admin/quizzes";
    private static final String PASSWORD = "CreateQuiz9";
    private static final LocalDate SURVEY_DAY = LocalDate.of(2027, 1, 3);

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JwtIssuer jwtIssuer;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JsonMapper json;

    private final List<String> fixtureAccounts = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @AfterEach
    void removeCommittedFixtures() {
        for (String account : fixtureAccounts) {
            jdbc.update("DELETE FROM quiz_operation WHERE user_account = ?", account);
            jdbc.update("DELETE FROM quiz WHERE created_by = ?", account);
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "SUPER_ADMIN"})
    void onlyUsesTheSignedInAccountAndCreatesAnUnpublishedDraft(String role) throws Exception {
        String account = createAccount(role, true, false);
        jdbc.update("UPDATE quiz_user SET password = ? WHERE account = ?", passwordEncoder.encode(PASSWORD), account);
        String token = loginAs(account, role);
        UUID operationId = UUID.randomUUID();
        String payload = json.writeValueAsString(Map.of(
                "operationId", operationId, "title", "  問卷草稿  ", "description", "  測試說明  ",
                "startDate", SURVEY_DAY, "endDate", SURVEY_DAY, "createdBy", "ignored_creator",
                "ownerAccount", "ignored_owner", "published", true, "status", "PUBLISHED", "version", 99));

        String response = createdBody(create(token, payload)
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.createdBy").value(account))
                .andExpect(jsonPath("$.data.ownerAccount").value(account))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.version").value(0)));
        long quizId = responseId(response);
        String shareCode = JsonPath.read(response, "$.data.shareCode");
        assertThat(UUID.fromString(shareCode).toString()).isEqualTo(shareCode);

        var stored = jdbc.queryForObject("""
                SELECT title, description, start_date, end_date, created_by, owner_account, is_published, version,
                       share_code, return_to_account, deleted_at, deleted_by
                FROM quiz WHERE id = ?
                """, (row, index) -> new StoredQuiz(row.getString("title"), row.getString("description"),
                row.getObject("start_date", LocalDate.class), row.getObject("end_date", LocalDate.class),
                row.getString("created_by"), row.getString("owner_account"), row.getBoolean("is_published"),
                row.getLong("version"), row.getString("share_code"), row.getString("return_to_account"),
                row.getObject("deleted_at", LocalDateTime.class), row.getString("deleted_by")), quizId);
        assertThat(stored).isEqualTo(new StoredQuiz("問卷草稿", "測試說明", SURVEY_DAY, SURVEY_DAY,
                account, account, false, 0, shareCode, null, null, null));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation
                WHERE user_account = ? AND operation_id = ? AND quiz_id = ? AND action = 'CREATE'
                  AND OCTET_LENGTH(request_hash) = 32
                """, Integer.class, account, operationId.toString(), quizId)).isEqualTo(1);
        assertCounts(account, 1);
    }

    @Test
    void storesTheApiCreationTimeAsUtcInMysql() throws Exception {
        String account = createAccount("ADMIN", true, false);
        UUID operationId = UUID.randomUUID();
        String response = createdBody(create(issue(account, "ADMIN"),
                payload(operationId, "時間驗收", "測試說明", SURVEY_DAY)));
        String createdAt = JsonPath.read(response, "$.data.createdAt");
        var apiUtc = LocalDateTime.ofInstant(Instant.parse(createdAt), ZoneOffset.UTC);
        // Read the stored DATETIME text to avoid introducing a JDBC timezone conversion in this assertion.
        var stored = jdbc.queryForObject("""
                SELECT DATE_FORMAT(q.created_at, '%Y-%m-%dT%H:%i:%s.%f') AS draft_created,
                       DATE_FORMAT(q.updated_at, '%Y-%m-%dT%H:%i:%s.%f') AS draft_updated,
                       DATE_FORMAT(o.completed_at, '%Y-%m-%dT%H:%i:%s.%f') AS operation_completed
                FROM quiz q JOIN quiz_operation o ON o.quiz_id = q.id
                WHERE q.id = ? AND o.user_account = ? AND o.operation_id = ?
                """, (row, index) -> List.of(LocalDateTime.parse(row.getString("draft_created")),
                LocalDateTime.parse(row.getString("draft_updated")),
                LocalDateTime.parse(row.getString("operation_completed"))), responseId(response), account,
                operationId.toString());
        assertThat(stored).as("draft creation, draft update and operation completion in UTC")
                .containsExactly(apiUtc, apiUtc, apiUtc);
    }

    @Test
    void rejectsMembersUnauthenticatedUsersAndSuspendedAdmins() throws Exception {
        String member = createAccount("MEMBER", true, false);
        String suspended = createAccount("ADMIN", true, true);
        String payload = payload(UUID.randomUUID(), "會員不可建立", "測試說明", SURVEY_DAY);
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isUnauthorized());
        create(issue(member, "MEMBER"), payload).andExpect(status().isForbidden());
        create(issue(suspended, "ADMIN"), payload).andExpect(status().isUnauthorized());
        assertCounts(member, 0);
        assertCounts(suspended, 0);
    }

    @Test
    void repeatedOperationReturnsOriginalResultAndRejectsChangedContent() throws Exception {
        String account = createAccount("ADMIN", true, false);
        UUID operationId = UUID.randomUUID();
        String initial = createdBody(create(issue(account, "ADMIN"),
                payload(operationId, "  同一次操作  ", "  測試說明  ", SURVEY_DAY)));
        String replay = createdBody(create(issue(account, "ADMIN"),
                payload(operationId, "同一次操作", "測試說明", SURVEY_DAY)));

        assertThat(json.readTree(replay)).isEqualTo(json.readTree(initial));
        create(issue(account, "ADMIN"), payload(operationId, "不同的內容", "測試說明", SURVEY_DAY))
                .andExpect(status().isConflict());
        assertCounts(account, 1);
        assertThat(jdbc.queryForObject("SELECT title FROM quiz WHERE id = ?", String.class, responseId(initial)))
                .isEqualTo("同一次操作");
    }

    @Test
    void concurrentRetriesReturnOneDraftAndOneOperationRecord() throws Exception {
        String account = createAccount("ADMIN", true, false);
        String token = issue(account, "ADMIN");
        String payload = payload(UUID.randomUUID(), "並行重送", "測試說明", SURVEY_DAY);
        var ready = new CyclicBarrier(2);
        String firstResult;
        String secondResult;
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<String> send = () -> {
                ready.await(10, TimeUnit.SECONDS);
                return createdBody(create(token, payload));
            };
            var first = executor.submit(send);
            var second = executor.submit(send);
            firstResult = first.get(20, TimeUnit.SECONDS);
            secondResult = second.get(20, TimeUnit.SECONDS);
        }
        assertThat(json.readTree(firstResult)).isEqualTo(json.readTree(secondResult));
        assertCounts(account, 1);
    }

    @Test
    void operationIdIsScopedToTheSignedInAccount() throws Exception {
        String admin = createAccount("ADMIN", true, false);
        String superAdmin = createAccount("SUPER_ADMIN", true, false);
        String payload = payload(UUID.randomUUID(), "各自操作", "測試說明", SURVEY_DAY);
        long first = responseId(createdBody(create(issue(admin, "ADMIN"), payload)));
        long second = responseId(createdBody(create(issue(superAdmin, "SUPER_ADMIN"), payload)));
        assertThat(first).isNotEqualTo(second);
        assertCounts(admin, 1);
        assertCounts(superAdmin, 1);
    }

    @Test
    void invalidFieldsDoNotCreateDraftsOrConsumeTheOperationId() throws Exception {
        String account = createAccount("ADMIN", true, false);
        String token = issue(account, "ADMIN");
        UUID operationId = UUID.randomUUID();
        create(token, "{}").andExpect(status().isBadRequest());
        create(token, payload(operationId, "x".repeat(201), "測試說明", SURVEY_DAY))
                .andExpect(status().isBadRequest());
        create(token, payload(operationId, "問卷", " ", SURVEY_DAY)).andExpect(status().isBadRequest());
        create(token, payload(operationId, "問卷", "問".repeat(21_846), SURVEY_DAY))
                .andExpect(status().isBadRequest());
        create(token, payload(operationId, "問卷", "測試說明", SURVEY_DAY.minusDays(1)))
                .andExpect(status().isBadRequest());
        assertCounts(account, 0);
        create(token, payload(operationId, "問卷", "測試說明", SURVEY_DAY)).andExpect(status().isCreated());
        assertCounts(account, 1);
    }

    private ResultActions create(String token, String payload) throws Exception {
        return mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(payload));
    }

    private String payload(UUID id, String title, String description, LocalDate endDate) {
        return json.writeValueAsString(Map.of("operationId", id, "title", title, "description", description,
                "startDate", SURVEY_DAY, "endDate", endDate));
    }

    private String loginAs(String account, String role) throws Exception {
        String request = json.writeValueAsString(Map.of("account", account, "password", PASSWORD));
        var result = mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value(role)).andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data.token");
    }

    private String issue(String account, String role) {
        return jwtIssuer.issue(new AuthenticatedUser(account, role, 0)).value();
    }

    private static String createdBody(ResultActions actions) throws Exception {
        return actions.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static long responseId(String response) {
        Number id = JsonPath.read(response, "$.data.id");
        return id.longValue();
    }

    private void assertCounts(String account, int expected) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz WHERE created_by = ?", Integer.class, account))
                .isEqualTo(expected);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_operation WHERE user_account = ?", Integer.class, account))
                .isEqualTo(expected);
    }

    private String createAccount(String role, boolean verified, boolean suspended) {
        String account = "quizcreate_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '問卷測試', '0900000000', ?, '2000-01-01', ?, ?, ?, 0,
                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid", role, verified, suspended);
        fixtureAccounts.add(account);
        return account;
    }

    private record StoredQuiz(String title, String description, LocalDate startDate, LocalDate endDate, String createdBy,
            String ownerAccount, boolean published, long version, String shareCode, String returnToAccount,
            LocalDateTime deletedAt, String deletedBy) {
    }
}
