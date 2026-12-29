package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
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
import org.junit.jupiter.params.provider.CsvSource;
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

import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class AdminApplicationApiMysqlTest {
    private static final String PATH = "/api/admin-applications";
    private static final String QUEUE_PATH = "/api/super-admin/admin-applications";
    private static final String REVIEW_PATH = QUEUE_PATH + "/{id}/review";
    private static final String APPROVE = "{\"decision\":\"APPROVED\"}";
    private static final String REJECT = "{\"decision\":\"REJECTED\",\"reviewNote\":\"  請補充說明  \"}";
    private static final String REQUEST = """
            {"reason":"  我想建立課程問卷  "}
            """;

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

    private final List<String> fixtureAccounts = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @AfterEach
    void removeCommittedFixtures() {
        for (String account : fixtureAccounts) {
            jdbc.update("DELETE FROM admin_application WHERE applicant_account = ?", account);
        }
        for (String account : fixtureAccounts) {
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        }
    }

    @Test
    void createsOnePendingApplicationAndReturnsConflictOnRetry() throws Exception {
        String account = createAccount("MEMBER", true, false);
        String token = issue(account);

        apply(token, REQUEST).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.status").value("PENDING"));
        apply(token, REQUEST).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("已有待審的管理員申請"));

        assertThat(applicationCount(account)).isEqualTo(1);
        assertThat(jdbc.queryForMap("""
                SELECT reason, status, reviewed_by, reviewed_at, review_note
                FROM admin_application WHERE applicant_account = ?
                """, account))
                .containsEntry("reason", "我想建立課程問卷").containsEntry("status", "PENDING")
                .containsEntry("reviewed_by", null).containsEntry("reviewed_at", null).containsEntry("review_note", null);
    }

    @Test
    void concurrentSubmissionsCreateOnlyOnePendingApplication() throws Exception {
        String account = createAccount("MEMBER", true, false);
        String token = issue(account);
        var ready = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> submit = () -> {
                ready.await(10, TimeUnit.SECONDS);
                return apply(token, REQUEST).andReturn().getResponse().getStatus();
            };
            var first = executor.submit(submit);
            var second = executor.submit(submit);
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
        }
        assertThat(applicationCount(account)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "SUPER_ADMIN"})
    void rejectsAccountsThatAlreadyHaveAdminPrivileges(String role) throws Exception {
        String account = createAccount(role, true, false);

        apply(issue(account), REQUEST).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("權限不足"));
        assertThat(applicationCount(account)).isZero();
    }

    @Test
    void requiresAuthenticationAndAnEligibleAccount() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(REQUEST))
                .andExpect(status().isUnauthorized());
        String unverified = createAccount("MEMBER", false, false);
        String suspended = createAccount("MEMBER", true, true);
        for (String account : List.of(unverified, suspended)) {
            apply(issue(account), REQUEST).andExpect(status().isUnauthorized());
            assertThat(applicationCount(account)).isZero();
        }
    }

    @Test
    void validatesReasonAndAcceptsFiveHundredUnicodeCharacters() throws Exception {
        String account = createAccount("MEMBER", true, false);
        String token = issue(account);
        for (String invalid : List.of("{}", reasonBody("  "), reasonBody("問".repeat(501)))) {
            apply(token, invalid).andExpect(status().isBadRequest());
        }
        assertThat(applicationCount(account)).isZero();
        apply(token, reasonBody("📋".repeat(500))).andExpect(status().isCreated());
    }

    @Test
    void keepsRejectedHistoryAndAcceptsANewApplication() throws Exception {
        String member = createAccount("MEMBER", true, false);
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        jdbc.update("""
                INSERT INTO admin_application
                    (applicant_account, reason, status, applied_at, reviewed_by, reviewed_at, review_note)
                VALUES (?, '第一次申請', 'REJECTED', UTC_TIMESTAMP(3), ?, UTC_TIMESTAMP(3), '說明不足')
                """, member, reviewer);

        apply(issue(member), REQUEST).andExpect(status().isCreated());
        assertThat(jdbc.queryForList("SELECT status FROM admin_application WHERE applicant_account = ?",
                String.class, member)).containsExactlyInAnyOrder("REJECTED", "PENDING");
    }

    @Test
    void approvalPromotesTheMemberAndInvalidatesOldJwt() throws Exception {
        String member = createAccount("MEMBER", true, false);
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        String password = "ReviewTest9";
        jdbc.update("UPDATE quiz_user SET password = ? WHERE account = ?", passwordEncoder.encode(password), member);
        String oldToken = issue(member);
        long id = submitApplication(member);

        review(issue(reviewer), id, APPROVE).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(applicationState(id)).containsEntry("status", "APPROVED").containsEntry("reviewed_by", reviewer)
                .containsEntry("review_note", null).hasEntrySatisfying("reviewed_at", value -> assertThat(value).isNotNull());
        assertThat(memberState(member)).containsEntry("role", "ADMIN").containsEntry("auth_version", 1);

        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
        var login = mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"%s\",\"password\":\"%s\"}".formatted(member, password)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String newToken = JsonPath.read(login, "$.data.token");
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("ADMIN"));
        mvc.perform(get("/api/admin/access").header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken))
                .andExpect(status().isNoContent());

        review(issue(reviewer), id, REJECT).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("申請已審核"));
        assertThat(memberState(member)).containsEntry("auth_version", 1);
        assertThat(applicationState(id)).containsEntry("status", "APPROVED");
    }

    @Test
    void rejectionRequiresAReasonAndPreservesMemberRoleAndVersion() throws Exception {
        String member = createAccount("MEMBER", true, false);
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        String reviewerToken = issue(reviewer);
        long id = submitApplication(member);

        for (String invalid : List.of("{\"decision\":\"REJECTED\"}", "{\"decision\":\"REJECTED\",\"reviewNote\":\"  \"}")) {
            review(reviewerToken, id, invalid).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("拒絕申請時必須填寫原因"));
        }
        review(reviewerToken, id, "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("請提供有效的審核結果，審核備註最多 500 字"));
        String tooLong = "{\"decision\":\"REJECTED\",\"reviewNote\":\"" + "字".repeat(501) + "\"}";
        review(reviewerToken, id, tooLong).andExpect(status().isBadRequest());
        assertThat(applicationState(id)).containsEntry("status", "PENDING");

        review(reviewerToken, id, REJECT).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        assertThat(applicationState(id)).containsEntry("status", "REJECTED")
                .containsEntry("reviewed_by", reviewer).containsEntry("review_note", "請補充說明");
        assertThat(memberState(member)).containsEntry("role", "MEMBER").containsEntry("auth_version", 0);
        review(reviewerToken, id, APPROVE).andExpect(status().isConflict());
        apply(issue(member), REQUEST).andExpect(status().isCreated());
    }

    @Test
    void rejectsBothReviewDecisionsFromNonSuperAdmins() throws Exception {
        String member = createAccount("MEMBER", true, false);
        String admin = createAccount("ADMIN", true, false);
        long id = submitApplication(member);

        for (String decision : List.of(APPROVE, REJECT)) {
            review(issue(member), id, decision).andExpect(status().isForbidden());
            review(issue(admin), id, decision).andExpect(status().isForbidden());
            mvc.perform(post(REVIEW_PATH, id).contentType(MediaType.APPLICATION_JSON).content(decision))
                    .andExpect(status().isUnauthorized());
        }
        assertThat(applicationState(id)).containsEntry("status", "PENDING");
    }

    @Test
    void concurrentReviewersCanApproveOnlyOnce() throws Exception {
        String member = createAccount("MEMBER", true, false);
        String firstReviewer = createAccount("SUPER_ADMIN", true, false);
        String secondReviewer = createAccount("SUPER_ADMIN", true, false);
        long id = submitApplication(member);
        String firstToken = issue(firstReviewer);
        String secondToken = issue(secondReviewer);
        var ready = new CyclicBarrier(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(concurrentApproval(ready, firstToken, id));
            var second = executor.submit(concurrentApproval(ready, secondToken, id));
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }

        assertThat(applicationState(id)).containsEntry("status", "APPROVED")
                .hasEntrySatisfying("reviewed_by", value -> assertThat(value).isIn(firstReviewer, secondReviewer));
        assertThat(memberState(member)).containsEntry("role", "ADMIN").containsEntry("auth_version", 1);
    }

    @ParameterizedTest
    @CsvSource({"MEMBER, true, true", "MEMBER, false, false", "ADMIN, true, false"})
    void cannotApproveButCanRejectAnIneligibleApplicant(String role, boolean verified, boolean suspended)
            throws Exception {
        String member = createAccount("MEMBER", true, false);
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        String token = issue(reviewer);
        long id = submitApplication(member);
        jdbc.update("UPDATE quiz_user SET role = ?, is_verified = ?, is_suspended = ? WHERE account = ?",
                role, verified, suspended, member);
        var originalApplication = applicationState(id);
        var originalMember = memberState(member);

        review(token, id, APPROVE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("申請人目前不符合申請資格"));
        assertThat(originalApplication).containsEntry("status", "PENDING");
        assertThat(applicationState(id)).isEqualTo(originalApplication);
        assertThat(memberState(member)).isEqualTo(originalMember);

        review(token, id, REJECT).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        var rejected = applicationState(id);
        assertThat(rejected).containsEntry("status", "REJECTED").containsEntry("reviewed_by", reviewer)
                .containsEntry("review_note", "請補充說明")
                .hasEntrySatisfying("reviewed_at", value -> assertThat(value).isNotNull());
        assertThat(memberState(member)).isEqualTo(originalMember);

        review(token, id, APPROVE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("申請已審核"));
        review(token, id, REJECT).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("申請已審核"));
        assertThat(applicationState(id)).isEqualTo(rejected);
    }

    @Test
    void deniesSelfReviewEvenIfTheApplicantIsNowASuperAdmin() throws Exception {
        String member = createAccount("MEMBER", true, false);
        long id = submitApplication(member);
        jdbc.update("UPDATE quiz_user SET role = 'SUPER_ADMIN' WHERE account = ?", member);
        String token = issue(member);
        var originalApplication = applicationState(id);

        for (String decision : List.of(APPROVE, REJECT)) {
            review(token, id, decision).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message").value("不能審核自己的管理員申請"));
        }
        assertThat(applicationState(id)).isEqualTo(originalApplication);
        assertThat(memberState(member)).containsEntry("role", "SUPER_ADMIN").containsEntry("auth_version", 0);
    }

    @Test
    void returnsNotFoundForAnUnknownApplication() throws Exception {
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        review(issue(reviewer), Long.MAX_VALUE, APPROVE).andExpect(status().isNotFound());
    }

    @Test
    void listsOnlyPendingApplicationsByDefaultWithStableTenItemPages() throws Exception {
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        String token = issue(reviewer);
        for (int i = 0; i < 11; i++) {
            long id = submitApplication(createAccount("MEMBER", true, false));
            jdbc.update("UPDATE admin_application SET applied_at = '2000-01-01 12:00:00.123' WHERE id = ?", id);
        }
        List<Long> ordered = applicationIds("PENDING");

        var first = mvc.perform(get(QUEUE_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(ordered.size()))
                .andExpect(jsonPath("$.data.totalPages").value(Math.ceilDiv(ordered.size(), 10)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var second = mvc.perform(get(QUEUE_PATH).param("page", "2").param("status", "PENDING")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.page").value(2))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(responseIds(first)).containsExactlyElementsOf(ordered.subList(0, 10));
        assertThat(responseIds(second)).containsExactlyElementsOf(ordered.subList(10, Math.min(20, ordered.size())));
        assertThat(JsonPath.<List<String>>read(first, "$.data.items[*].status")).containsOnly("PENDING");
        mvc.perform(get(QUEUE_PATH).param("page", String.valueOf(Integer.MAX_VALUE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.totalItems").value(ordered.size()));
    }

    @Test
    void filtersReviewedApplicationsAndOnlyReturnsReviewFields() throws Exception {
        String reviewer = createAccount("SUPER_ADMIN", true, false);
        String token = issue(reviewer);
        String approvedAccount = createAccount("MEMBER", true, false);
        String rejectedAccount = createAccount("MEMBER", true, false);
        long approvedId = submitApplication(approvedAccount);
        long rejectedId = submitApplication(rejectedAccount);
        review(token, approvedId, APPROVE).andExpect(status().isOk());
        review(token, rejectedId, REJECT).andExpect(status().isOk());

        assertReviewedApplication(token, "APPROVED", approvedId, approvedAccount, reviewer, null);
        assertReviewedApplication(token, "REJECTED", rejectedId, rejectedAccount, reviewer, "請補充說明");
    }

    @Test
    void deniesTheQueueToNonSuperAdmins() throws Exception {
        mvc.perform(get(QUEUE_PATH)).andExpect(status().isUnauthorized());
        for (String role : List.of("MEMBER", "ADMIN")) {
            String account = createAccount(role, true, false);
            mvc.perform(get(QUEUE_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(account)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void rejectsInvalidListParameters() throws Exception {
        String token = issue(createAccount("SUPER_ADMIN", true, false));
        mvc.perform(get(QUEUE_PATH).param("status", "INVALID").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest());
        for (String page : List.of("0", "-1", "one", "2147483648")) {
            mvc.perform(get(QUEUE_PATH).param("page", page).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isBadRequest());
        }
    }

    private void assertReviewedApplication(String token, String statusName, long id, String account, String reviewer,
            String note) throws Exception {
        List<Long> expected = applicationIds(statusName);
        int position = expected.indexOf(id);
        assertThat(position).isNotNegative();
        String body = mvc.perform(get(QUEUE_PATH).param("status", statusName).param("page", String.valueOf(position / 10 + 1))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalItems").value(expected.size()))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> rows = JsonPath.read(body, "$.data.items");
        assertThat(rows).allSatisfy(row -> assertThat(row).containsEntry("status", statusName));
        var item = rows.get(position % 10);
        assertThat(((Number) item.get("id")).longValue()).isEqualTo(id);
        assertThat(item).containsEntry("applicantAccount", account).containsEntry("reviewedBy", reviewer)
                .containsEntry("reviewNote", note).containsEntry("reason", "我想建立課程問卷")
                .hasEntrySatisfying("appliedAt", value -> assertThat(value.toString()).endsWith("Z"))
                .hasEntrySatisfying("reviewedAt", value -> assertThat(value.toString()).endsWith("Z"))
                .doesNotContainKeys("password", "email", "phone", "birthDate");
    }

    private List<Long> applicationIds(String statusName) {
        return jdbc.queryForList("SELECT id FROM admin_application WHERE status = ? ORDER BY applied_at, id",
                Long.class, statusName);
    }

    private static List<Long> responseIds(String body) {
        List<Number> ids = JsonPath.read(body, "$.data.items[*].id");
        return ids.stream().map(Number::longValue).toList();
    }

    private Callable<Integer> concurrentApproval(CyclicBarrier ready, String token, long id) {
        return () -> {
            ready.await(10, TimeUnit.SECONDS);
            return review(token, id, APPROVE).andReturn().getResponse().getStatus();
        };
    }

    private long submitApplication(String account) throws Exception {
        var response = apply(issue(account), REQUEST).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Number id = JsonPath.read(response, "$.data.id");
        return id.longValue();
    }

    private Map<String, Object> applicationState(long id) {
        return jdbc.queryForMap("""
                SELECT status, reviewed_by, reviewed_at, review_note FROM admin_application WHERE id = ?
                """, id);
    }

    private Map<String, Object> memberState(String account) {
        return jdbc.queryForMap("SELECT role, auth_version FROM quiz_user WHERE account = ?", account);
    }

    private ResultActions review(String token, long id, String body) throws Exception {
        return mvc.perform(post(REVIEW_PATH, id).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions apply(String token, String body) throws Exception {
        return mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String reasonBody(String reason) {
        return "{\"reason\":\"" + reason + "\"}";
    }

    private String issue(String account) {
        return jwtIssuer.issue(new AuthenticatedUser(account, "MEMBER", 0)).value();
    }

    private int applicationCount(String account) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM admin_application WHERE applicant_account = ?",
                Integer.class, account);
    }

    private String createAccount(String role, boolean verified, boolean suspended) {
        String account = "apply_" + UUID.randomUUID().toString().replace("-", "");
        fixtureAccounts.add(account);
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', 'Application test', '0900000000', ?, '2000-01-01', ?,
                    ?, ?, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid", role, verified, suspended);
        return account;
    }
}
