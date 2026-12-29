package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockStatic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.json.JsonMapper;
import tw.edu.survey.dao.QuizAnswerDetailDao;
import tw.edu.survey.dao.QuizOperationDao;
import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.entity.QuizAnswerDetail;
import tw.edu.survey.entity.QuizOperation;
import tw.edu.survey.entity.QuizSubmission;
import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class QuizQuestionApiMysqlTest {
    private static final String PATH = "/api/admin/quizzes/{id}/questions";
    private static final String PROFILE_PATH = "/api/me/profile";
    private static final String SUBMIT_PATH = "/api/quizzes/{shareCode}/submissions";
    private static final String OWN_SUBMISSION_PATH = SUBMIT_PATH + "/me";
    private static final String FORM_PATH = "/api/quizzes/{shareCode}/form";
    private static final String DRAFT_PATH = "/api/admin/quizzes/{id}";
    private static final String STATISTICS_PATH = DRAFT_PATH + "/statistics";
    private static final String SUBMISSION_DIRECTORY_PATH = DRAFT_PATH + "/submissions";
    private static final String SUBMISSION_DETAIL_PATH = SUBMISSION_DIRECTORY_PATH + "/{submissionId}";
    private static final String SUBMISSION_CSV_PATH = DRAFT_PATH + "/submissions.csv";
    private static final String PURGE_PATH = DRAFT_PATH + "/purge";
    private static final String RESTORE_PATH = DRAFT_PATH + "/restore";
    private static final String QUIZ_DIRECTORY_PATH = "/api/admin/quizzes";
    private static final String TRASH_DIRECTORY_PATH = "/api/admin/quizzes/trash";
    private static final String TRASH_PATH = DRAFT_PATH + "/trash";
    private static final String UNPUBLISH_PATH = DRAFT_PATH + "/unpublish";
    private static final String COPY_PATH = DRAFT_PATH + "/copy";
    private static final String PUBLISH_PATH = DRAFT_PATH + "/publish";
    private static final String EDIT_PATH = PATH + "/{questionId}";
    private static final String REORDER_PATH = PATH + "/order";

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JwtIssuer jwtIssuer;

    @Autowired
    private JsonMapper json;

    @MockitoSpyBean
    private QuizSubmissionDao submissionDao;

    @MockitoSpyBean
    private QuizAnswerDetailDao answerDetailDao;

    @MockitoSpyBean
    private QuizOperationDao operationDao;

    private final List<String> fixtureAccounts = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @AfterEach
    void removeCommittedFixtures() {
        for (String account : fixtureAccounts) {
            jdbc.update("""
                    DELETE r FROM quiz_purge_receipt r JOIN quiz_operation o ON o.quiz_id = r.quiz_id
                    WHERE o.user_account = ? AND o.action = 'PURGE'
                    """, account);
            jdbc.update("DELETE FROM quiz_operation WHERE user_account = ?", account);
        }
        for (String account : fixtureAccounts) {
            jdbc.update("""
                    DELETE s FROM quiz_submission s JOIN quiz q ON q.id = s.quiz_id WHERE q.created_by = ?
                    """, account);
            jdbc.update("DELETE FROM quiz WHERE created_by = ?", account);
        }
        for (String account : fixtureAccounts) {
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        }
    }

    @Test
    void onlyCurrentOwnerAndSuperAdminCanAddQuestions() throws Exception {
        String formerOwner = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        long quiz = createQuiz(formerOwner, owner, 0);
        String first = body(UUID.randomUUID(), 0, "TEXT", "目前管理者可新增", null);
        mvc.perform(post(PATH, quiz).contentType(MediaType.APPLICATION_JSON).content(first))
                .andExpect(status().isUnauthorized());
        add(issue(formerOwner), quiz, first).andExpect(status().isForbidden());
        add(issue(member), quiz, first).andExpect(status().isForbidden());
        add(issue(owner), Long.MAX_VALUE, first).andExpect(status().isNotFound());
        assertCounts(quiz, 0, 0, 0L, 0);

        add(issue(owner), quiz, first).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.questionNo").value(1));
        add(issue(superAdmin), quiz, body(UUID.randomUUID(), 1, "TEXT", "超級管理員可新增", null))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.questionNo").value(2));
        assertCounts(quiz, 2, 0, 2L, 2);
        assertThat(jdbc.queryForObject("SELECT owner_account FROM quiz WHERE id = ?", String.class, quiz))
                .isEqualTo(owner);
    }

    @Test
    void persistsAllThreeTypesOptionOrderAndUtcVersionOnANewDraft() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuizThroughApi(token);
        UUID singleKey = UUID.randomUUID();
        String single = content(add(token, quiz,
                body(singleKey, 0, "SINGLE", "  單選題  ", List.of("  甲  ", "乙"), true))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.quizId").value(quiz)).andExpect(jsonPath("$.data.required").value(true))
                .andExpect(jsonPath("$.data.questionNo").value(1)).andExpect(jsonPath("$.data.type").value("SINGLE"))
                .andExpect(jsonPath("$.data.options[0].optionNo").value(1))
                .andExpect(jsonPath("$.data.options[1].optionNo").value(2))
                .andExpect(jsonPath("$.data.options[0].text").value("甲")).andReturn());
        assertUtcTimes(quiz, owner, singleKey, JsonPath.read(single, "$.data.updatedAt"));
        String multiple = content(add(token, quiz,
                body(UUID.randomUUID(), 1, "MULTIPLE", "多選題", List.of("A", "B", "C")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.type").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.questionNo").value(2)).andExpect(jsonPath("$.data.version").value(2))
                .andReturn());
        String text = content(add(token, quiz, body(UUID.randomUUID(), 2, "TEXT", "文字題", null))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.type").value("TEXT"))
                .andExpect(jsonPath("$.data.questionNo").value(3)).andExpect(jsonPath("$.data.version").value(3))
                .andExpect(jsonPath("$.data.required").value(false)).andExpect(jsonPath("$.data.options").isEmpty())
                .andReturn());

        assertThat(jdbc.query("""
                SELECT id, title, type, question_no, is_required FROM question WHERE quiz_id = ? ORDER BY question_no
                """, (row, index) -> new StoredQuestion(row.getLong("id"), row.getString("title"),
                row.getString("type"), row.getInt("question_no"), row.getBoolean("is_required")), quiz))
                .containsExactly(new StoredQuestion(id(single), "單選題", "SINGLE", 1, true),
                        new StoredQuestion(id(multiple), "多選題", "MULTIPLE", 2, false),
                        new StoredQuestion(id(text), "文字題", "TEXT", 3, false));
        assertOptions(single, List.of("甲", "乙"));
        assertOptions(multiple, List.of("A", "B", "C"));
        assertOptions(text, List.of());
        assertCounts(quiz, 3, 5, 3L, 3);
        assertThat(jdbc.queryForObject("SELECT is_published FROM quiz WHERE id = ?", Boolean.class, quiz)).isFalse();
    }

    @Test
    void missingRequiredFieldDefaultsToAnOptionalQuestion() throws Exception {
        String owner = createAccount("ADMIN");
        long quiz = createQuiz(owner, owner, 0);
        String request = body(UUID.randomUUID(), 0, "TEXT", "未指定必填", null, null);
        add(issue(owner), quiz, request)
                .andExpect(result -> assertThat(result.getResponse().getStatus())
                        .as("resolved request exception: %s", result.getResolvedException()).isEqualTo(201))
                .andExpect(jsonPath("$.data.required").value(false));
        assertCounts(quiz, 1, 0, 1L, 1);
    }

    @Test
    void validatesOptionCountsBlanksDuplicatesTypesAndUnicodeLimits() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        UUID key = UUID.randomUUID();
        List<String> tooMany = IntStream.rangeClosed(1, 31).mapToObj(i -> "選項" + i).toList();
        for (String invalid : List.of(
                body(key, 0, "SINGLE", "題目", null),
                body(key, 0, "MULTIPLE", "題目", List.of("唯一")),
                body(key, 0, "MULTIPLE", "題目", tooMany),
                body(key, 0, "SINGLE", "題目", List.of("選項", " 選項 ")),
                body(key, 0, "SINGLE", "題目", List.of("選項", "  ")),
                body(key, 0, "SINGLE", "題目", Arrays.asList("選項", null)),
                body(key, 0, "SINGLE", "題目", List.of("選項", "📋".repeat(256))),
                body(key, 0, "TEXT", "題目", List.of("文字題不能有選項")),
                body(key, 0, "TEXT", "📋".repeat(256), List.of()),
                body(key, 0, "UNKNOWN", "題目", List.of()),
                body(key, -1, "TEXT", "題目", List.of()),
                "{}")) {
            add(token, quiz, invalid).andExpect(status().isBadRequest());
        }
        assertCounts(quiz, 0, 0, 0L, 0);
        var thirty = new ArrayList<>(tooMany.subList(0, 29));
        thirty.add("📋".repeat(255));
        add(token, quiz, body(key, 0, "MULTIPLE", "📋".repeat(255), thirty))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.options.length()").value(30));
        assertCounts(quiz, 1, 30, 1L, 1);
    }

    @Test
    void publishedTrashedAndPreviouslyAnsweredQuizzesRejectNewQuestions() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        String member = createAccount("MEMBER");
        long published = createQuiz(owner, owner, 0);
        long trash = createQuiz(owner, owner, 0);
        long answered = createQuiz(owner, owner, 0);
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", published);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試回覆', '0900000000', 'snapshot@example.invalid', 23, UTC_TIMESTAMP(3))
                """, answered, member);

        for (long blocked : List.of(published, trash, answered)) {
            add(token, blocked, body(UUID.randomUUID(), 0, "TEXT", "不能新增", null))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("僅能修改尚無填答的草稿問卷"));
            assertCounts(blocked, 0, 0, 0L, 0);
        }
    }

    @Test
    void permitsTheHundredthQuestionAndRejectsTheNext() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        List<Object[]> rows = IntStream.rangeClosed(1, 99)
                .mapToObj(number -> new Object[]{quiz, number, "既有題目" + number}).toList();
        jdbc.batchUpdate("INSERT INTO question (quiz_id, question_no, title, type) VALUES (?, ?, ?, 'TEXT')", rows);

        add(token, quiz, body(UUID.randomUUID(), 0, "TEXT", "第 100 題", List.of()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.questionNo").value(100));
        add(token, quiz, body(UUID.randomUUID(), 1, "TEXT", "第 101 題", List.of()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("每份問卷最多 100 題"));
        assertCounts(quiz, 100, 0, 1L, 1);
    }

    @Test
    void retriesReturnTheOriginalQuestionAndStaleWritesOrChangedContentConflict() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long otherQuiz = createQuiz(owner, owner, 0);
        UUID key = UUID.randomUUID();
        String request = body(key, 0, "SINGLE", "題目", List.of("甲", "乙"));
        String first = content(add(token, quiz, request).andExpect(status().isCreated()).andReturn());

        String replay = content(add(token, quiz, body(key, 0, "SINGLE", " 題目 ", List.of(" 甲 ", "乙")))
                .andExpect(status().isCreated()).andReturn());
        assertThat(json.readTree(replay)).isEqualTo(json.readTree(first));
        add(token, quiz, body(UUID.randomUUID(), 0, "TEXT", "過舊版本", null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        add(token, quiz, body(key, 0, "SINGLE", "變更內容", List.of("甲", "乙")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        add(token, otherQuiz, request).andExpect(status().isConflict());
        assertCounts(quiz, 1, 2, 1L, 1);
        assertCounts(otherQuiz, 0, 0, 0L, 0);
    }

    @Test
    void replayRequiresCurrentAuthorizationAfterQuizOwnershipChanges() throws Exception {
        String owner = createAccount("ADMIN");
        String newOwner = createAccount("ADMIN");
        long quiz = createQuiz(owner, owner, 0);
        String request = body(UUID.randomUUID(), 0, "MULTIPLE", "題目", List.of("甲", "乙"));
        String token = issue(owner);
        add(token, quiz, request).andExpect(status().isCreated());
        jdbc.update("UPDATE quiz SET owner_account = ?, version = version + 1 WHERE id = ?", newOwner, quiz);

        add(token, quiz, request).andExpect(status().isForbidden());
        assertCounts(quiz, 1, 2, 2L, 1);
    }

    @Test
    void simultaneousRetriesOfOneOperationPersistOnlyOneQuestion() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        String request = body(UUID.randomUUID(), 0, "MULTIPLE", "題目", List.of("甲", "乙"));
        var responses = race(() -> add(token, quiz, request), () -> add(token, quiz, request));
        assertThat(responses).allSatisfy(response -> assertThat(response.getResponse().getStatus()).isEqualTo(201));
        assertThat(json.readTree(content(responses.get(0)))).isEqualTo(json.readTree(content(responses.get(1))));
        assertCounts(quiz, 1, 2, 1L, 1);
    }

    @RepeatedTest(20)
    void simultaneousDifferentEditsOfOneVersionOnlyCommitOneQuestion() throws Exception {
        String owner = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String ownerToken = issue(owner);
        String adminToken = issue(superAdmin);
        long quiz = createQuiz(owner, owner, 0);
        String first = body(UUID.randomUUID(), 0, "SINGLE", "第一位", List.of("甲", "乙"));
        String second = body(UUID.randomUUID(), 0, "MULTIPLE", "第二位", List.of("A", "B"));
        var responses = race(() -> add(ownerToken, quiz, first), () -> add(adminToken, quiz, second));

        assertThat(responses).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(201, 409);
        var conflict = responses.stream().filter(result -> result.getResponse().getStatus() == 409)
                .findFirst().orElseThrow();
        assertThat(JsonPath.<String>read(content(conflict), "$.message")).isEqualTo("問卷版本已變更，請重新載入");
        assertCounts(quiz, 1, 2, 1L, 1);
    }

    @Test
    void versionWriteFailureRollsBackQuestionOptionsAndOperation() {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, Long.MAX_VALUE);
        String request = body(UUID.randomUUID(), Long.MAX_VALUE, "SINGLE", "測試交易回滾", List.of("甲", "乙"));

        assertThatThrownBy(() -> add(token, quiz, request)).hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("BIGINT value is out of range");
        assertCounts(quiz, 0, 0, Long.MAX_VALUE, 0);
    }

    @Test
    void draftIsVisibleOnlyToTheCurrentOwnerAndSuperAdmin() throws Exception {
        String formerOwner = createAccount("ADMIN");
        String currentOwner = createAccount("ADMIN");
        String unrelatedAdmin = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        long quiz = createQuiz(formerOwner, currentOwner, 5);

        mvc.perform(get(DRAFT_PATH, quiz)).andExpect(status().isUnauthorized());
        for (String account : List.of(formerOwner, unrelatedAdmin, member)) {
            readDraft(issue(account), quiz).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.data.title").doesNotExist());
        }
        readDraft(issue(currentOwner), Long.MAX_VALUE).andExpect(status().isNotFound());
        String ownerView = content(readDraft(issue(currentOwner), quiz).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.createdBy").value(formerOwner))
                .andExpect(jsonPath("$.data.ownerAccount").value(currentOwner)).andReturn());
        String adminView = content(readDraft(issue(superAdmin), quiz).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(adminView)).isEqualTo(json.readTree(ownerView));
        assertCounts(quiz, 0, 0, 5L, 0);
    }

    @Test
    void draftWithNoQuestionsReturnsAnEmptyArrayAndTheStoredUtcTimes() throws Exception {
        String owner = createAccount("ADMIN");
        long quiz = createQuiz(owner, owner, 0);
        jdbc.update("""
                UPDATE quiz SET created_at = '2027-01-01 02:03:04.123', updated_at = '2027-01-02 03:04:05.456'
                WHERE id = ?
                """, quiz);
        readDraft(issue(owner), quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(quiz))
                .andExpect(jsonPath("$.data.title").value("題目測試"))
                .andExpect(jsonPath("$.data.description").value("測試說明"))
                .andExpect(jsonPath("$.data.startDate").value("2027-01-03"))
                .andExpect(jsonPath("$.data.endDate").value("2027-01-03"))
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.questionsEditable").value(true))
                .andExpect(jsonPath("$.data.createdAt").value("2027-01-01T02:03:04.123Z"))
                .andExpect(jsonPath("$.data.updatedAt").value("2027-01-02T03:04:05.456Z"))
                .andExpect(jsonPath("$.data.questions").isArray())
                .andExpect(jsonPath("$.data.questions").isEmpty());
        assertCounts(quiz, 0, 0, 0L, 0);
    }

    @Test
    void draftOrdersQuestionsAndOptionsByTheirStoredSequence() throws Exception {
        String owner = createAccount("ADMIN");
        long quiz = createQuiz(owner, owner, 9);
        long otherQuiz = createQuiz(owner, owner, 0);
        long text = seedQuestion(quiz, 3, "文字題", "TEXT", false);
        long multiple = seedQuestion(quiz, 2, "多選題", "MULTIPLE", true);
        long single = seedQuestion(quiz, 1, "單選題", "SINGLE", false);
        long unrelated = seedQuestion(otherQuiz, 1, "其他問卷", "SINGLE", false);
        long optionB = seedOption(single, 2, "乙");
        seedOption(unrelated, 1, "不可混入");
        long optionC = seedOption(multiple, 3, "C");
        long optionA = seedOption(single, 1, "甲");
        seedOption(multiple, 2, "B");
        seedOption(multiple, 1, "A");

        readDraft(issue(owner), quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(9))
                .andExpect(jsonPath("$.data.questions.length()").value(3))
                .andExpect(jsonPath("$.data.questions[0].id").value(single))
                .andExpect(jsonPath("$.data.questions[0].questionNo").value(1))
                .andExpect(jsonPath("$.data.questions[0].title").value("單選題"))
                .andExpect(jsonPath("$.data.questions[0].type").value("SINGLE"))
                .andExpect(jsonPath("$.data.questions[0].required").value(false))
                .andExpect(jsonPath("$.data.questions[0].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[0].options[0].id").value(optionA))
                .andExpect(jsonPath("$.data.questions[0].options[0].optionNo").value(1))
                .andExpect(jsonPath("$.data.questions[0].options[0].text").value("甲"))
                .andExpect(jsonPath("$.data.questions[0].options[1].id").value(optionB))
                .andExpect(jsonPath("$.data.questions[0].options[1].text").value("乙"))
                .andExpect(jsonPath("$.data.questions[1].id").value(multiple))
                .andExpect(jsonPath("$.data.questions[1].questionNo").value(2))
                .andExpect(jsonPath("$.data.questions[1].type").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.questions[1].required").value(true))
                .andExpect(jsonPath("$.data.questions[1].options.length()").value(3))
                .andExpect(jsonPath("$.data.questions[1].options[0].text").value("A"))
                .andExpect(jsonPath("$.data.questions[1].options[1].text").value("B"))
                .andExpect(jsonPath("$.data.questions[1].options[2].id").value(optionC))
                .andExpect(jsonPath("$.data.questions[1].options[2].text").value("C"))
                .andExpect(jsonPath("$.data.questions[2].id").value(text))
                .andExpect(jsonPath("$.data.questions[2].questionNo").value(3))
                .andExpect(jsonPath("$.data.questions[2].type").value("TEXT"))
                .andExpect(jsonPath("$.data.questions[2].options").isArray())
                .andExpect(jsonPath("$.data.questions[2].options").isEmpty());
        assertCounts(quiz, 3, 5, 9L, 0);
    }

    @Test
    void draftReloadAfterVersionConflictReturnsTheNewQuestionAndAllowsTheNextEdit() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String superAdminToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createQuizThroughApi(ownerToken);
        String firstAdd = content(add(ownerToken, quiz,
                body(UUID.randomUUID(), 0, "TEXT", "第一題", null)).andExpect(status().isCreated()).andReturn());
        long firstId = id(firstAdd);
        String updatedAt = JsonPath.read(firstAdd, "$.data.updatedAt");
        add(superAdminToken, quiz, body(UUID.randomUUID(), 0, "TEXT", "過舊修改", null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));

        String response = content(readDraft(superAdminToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questions.length()").value(1))
                .andExpect(jsonPath("$.data.questions[0].id").value(firstId))
                .andExpect(jsonPath("$.data.updatedAt").value(updatedAt)).andReturn());
        Number freshVersion = JsonPath.read(response, "$.data.version");
        assertThat(freshVersion.longValue()).isEqualTo(1L);
        assertCounts(quiz, 1, 0, 1L, 1);
        add(superAdminToken, quiz, body(UUID.randomUUID(), freshVersion.longValue(), "TEXT", "第二題", null))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.version").value(2));
        readDraft(ownerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.questions.length()").value(2))
                .andExpect(jsonPath("$.data.questions[1].title").value("第二題"));
        assertCounts(quiz, 2, 0, 2L, 2);
    }

    @Test
    void draftWithAnswersIsReadableButLockedAndNonDraftStatesReturnConflict() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        String respondent = createAccount("MEMBER");
        long answered = createQuiz(owner, owner, 7);
        long published = createQuiz(owner, owner, 0);
        long trash = createQuiz(owner, owner, 0);
        seedQuestion(answered, 1, "已作答題目", "TEXT", true);
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", published);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試作答', '0900000000', 'snapshot@example.invalid', 23, UTC_TIMESTAMP(3))
                """, answered, respondent);

        readDraft(token, answered).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questionsEditable").value(false))
                .andExpect(jsonPath("$.data.questions[0].title").value("已作答題目"));
        for (long blocked : List.of(published, trash)) {
            readDraft(token, blocked).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("此問卷目前不是草稿"));
        }
        assertCounts(answered, 1, 0, 7L, 0);
    }

    @Test
    void editRequiresCurrentOwnershipOrSuperAdminAndChecksQuestionMembership() throws Exception {
        String formerOwner = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String anotherAdmin = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        long quiz = createQuiz(formerOwner, owner, 0);
        long question = seedQuestion(quiz, 1, "原文字題", "TEXT", false);
        long foreignQuiz = createQuiz(owner, owner, 0);
        long foreignQuestion = seedQuestion(foreignQuiz, 1, "別份問卷", "TEXT", false);

        String first = body(UUID.randomUUID(), 0, "TEXT", "修改一", null);
        mvc.perform(put(EDIT_PATH, quiz, question).contentType(MediaType.APPLICATION_JSON).content(first))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(formerOwner, anotherAdmin, member)) {
            edit(issue(denied), quiz, question, first).andExpect(status().isForbidden());
        }
        edit(issue(owner), quiz, foreignQuestion, first).andExpect(status().isNotFound());
        edit(issue(superAdmin), quiz, Long.MAX_VALUE, first).andExpect(status().isNotFound());
        edit(issue(superAdmin), Long.MAX_VALUE, foreignQuestion, first).andExpect(status().isNotFound());
        assertEditState(quiz, 1, 0, 0L, 0);
        assertEditState(foreignQuiz, 1, 0, 0L, 0);

        edit(issue(owner), quiz, question, first).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1));
        edit(issue(superAdmin), quiz, question, body(UUID.randomUUID(), 1, "TEXT", "修改二", null))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(2));
        assertQuestion(question, "修改二", "TEXT", 1, false);
        assertEditState(quiz, 1, 0, 2L, 2);
        assertQuestion(foreignQuestion, "別份問卷", "TEXT", 1, false);
    }

    @Test
    void editReordersRetainedOptionsAndPreservesQuestionIdentity() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 4);
        long sibling = seedQuestion(quiz, 1, "相鄰題目", "TEXT", true);
        long question = seedQuestion(quiz, 2, "原本單選", "SINGLE", false);
        long a = seedOption(question, 1, "甲");
        long b = seedOption(question, 2, "乙");
        long removed = seedOption(question, 3, "丙");
        UUID operation = UUID.randomUUID();

        String response = content(edit(token, quiz, question,
                body(operation, 4, "MULTIPLE", "  調整成多選  ", List.of(" 乙 ", "甲", "丁"), true))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.id").value(question))
                .andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.questionNo").value(2))
                .andExpect(jsonPath("$.data.type").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.required").value(true))
                .andExpect(jsonPath("$.data.version").value(5))
                .andExpect(jsonPath("$.data.options[0].id").value(b))
                .andExpect(jsonPath("$.data.options[0].optionNo").value(1))
                .andExpect(jsonPath("$.data.options[1].id").value(a))
                .andExpect(jsonPath("$.data.options[1].optionNo").value(2))
                .andReturn());

        assertQuestion(question, "調整成多選", "MULTIPLE", 2, true);
        assertQuestion(sibling, "相鄰題目", "TEXT", 1, true);
        assertOptions(response, List.of("乙", "甲", "丁"));
        var options = storedOptions(question);
        assertThat(options).startsWith(new StoredOption(b, 1, "乙"), new StoredOption(a, 2, "甲"));
        assertThat(options.get(2).id()).isNotIn(a, b, removed);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_option WHERE id = ?", Integer.class, removed))
                .isZero();
        assertUtcTimes(quiz, owner, operation, JsonPath.read(response, "$.data.updatedAt"));
        assertEditState(quiz, 2, 3, 5L, 1);
    }

    @Test
    void editSupportsTypeChangesAndRemovesChoicesOnlyWhenTheyAreNoLongerPresent() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long question = seedQuestion(quiz, 1, "原文字題", "TEXT", true);

        String single = content(edit(token, quiz, question,
                body(UUID.randomUUID(), 0, "SINGLE", "改成單選", List.of("A", "B"), null))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.type").value("SINGLE"))
                .andExpect(jsonPath("$.data.required").value(false)).andReturn());
        assertQuestion(question, "改成單選", "SINGLE", 1, false);
        assertOptions(single, List.of("A", "B"));
        var previous = storedOptions(question);

        String multiple = content(edit(token, quiz, question,
                body(UUID.randomUUID(), 1, "MULTIPLE", "改成多選", List.of("A", "B", "C"), true))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.type").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.required").value(true)).andReturn());
        assertQuestion(question, "改成多選", "MULTIPLE", 1, true);
        assertOptions(multiple, List.of("A", "B", "C"));
        assertThat(storedOptions(question).subList(0, 2)).isEqualTo(previous);

        edit(token, quiz, question, body(UUID.randomUUID(), 2, "TEXT", "改回文字", null))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(question))
                .andExpect(jsonPath("$.data.questionNo").value(1)).andExpect(jsonPath("$.data.options").isEmpty());
        assertQuestion(question, "改回文字", "TEXT", 1, false);
        assertThat(storedOptions(question)).isEmpty();
        assertEditState(quiz, 1, 0, 3L, 3);
    }

    @Test
    void editValidatesAllOptionRulesWithoutChangingTheStoredDraft() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 2);
        long question = seedQuestion(quiz, 1, "原單選題", "SINGLE", true);
        seedOption(question, 1, "甲");
        seedOption(question, 2, "乙");
        var original = storedOptions(question);
        UUID operation = UUID.randomUUID();
        var thirtyOne = IntStream.rangeClosed(1, 31).mapToObj(number -> "選項" + number).toList();
        for (String invalid : List.of(
                body(operation, 2, "SINGLE", "選擇題", null),
                body(operation, 2, "MULTIPLE", "選擇題", List.of("一項")),
                body(operation, 2, "MULTIPLE", "選擇題", thirtyOne),
                body(operation, 2, "SINGLE", "選擇題", List.of(" 甲 ", "甲")),
                body(operation, 2, "SINGLE", "選擇題", List.of("甲", "  ")),
                body(operation, 2, "SINGLE", "選擇題", Arrays.asList("甲", null)),
                body(operation, 2, "SINGLE", "選擇題", List.of("甲", "📋".repeat(256))),
                body(operation, 2, "TEXT", "文字題", List.of("不能有選項")),
                body(operation, 2, "TEXT", "📋".repeat(256), null),
                body(operation, 2, "UNKNOWN", "題目", null),
                body(operation, -1, "TEXT", "題目", null),
                "{}")) {
            edit(token, quiz, question, invalid).andExpect(status().isBadRequest());
        }
        assertEditState(quiz, 1, 2, 2L, 0);
        assertThat(storedOptions(question)).isEqualTo(original);
        assertQuestion(question, "原單選題", "SINGLE", 1, true);

        var thirty = new ArrayList<>(thirtyOne.subList(0, 29));
        thirty.add("📋".repeat(255));
        edit(token, quiz, question, body(operation, 2, "MULTIPLE", "📋".repeat(255), thirty))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.options.length()").value(30));
        assertEditState(quiz, 1, 30, 3L, 1);
    }

    @Test
    void editReplayReturnsTheOriginalResultAndOnlyUpdatesOneVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        UUID addKey = UUID.randomUUID();
        long question = id(content(add(token, quiz, body(addKey, 0, "SINGLE", "原本", List.of("A", "B")))
                .andExpect(status().isCreated()).andReturn()));
        long sibling = seedQuestion(quiz, 2, "相鄰題目", "TEXT", false);

        edit(token, quiz, question, body(addKey, 1, "MULTIPLE", "跨操作重用", List.of("B", "A")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        UUID editKey = UUID.randomUUID();
        String changed = body(editKey, 1, "MULTIPLE", "改過", List.of("B", "A", "C"));
        String first = content(edit(token, quiz, question, changed).andExpect(status().isOk()).andReturn());
        var after = storedOptions(question);
        String replay = content(edit(token, quiz, question,
                body(editKey, 1, "MULTIPLE", " 改過 ", List.of(" B ", "A", "C")))
                .andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(replay)).isEqualTo(json.readTree(first));
        edit(token, quiz, question, body(UUID.randomUUID(), 1, "TEXT", "舊版本", null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        edit(token, quiz, question, body(editKey, 1, "MULTIPLE", "不同內容", List.of("B", "A", "C")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        edit(token, quiz, sibling, changed).andExpect(status().isConflict());
        assertThat(storedOptions(question)).isEqualTo(after);
        assertQuestion(question, "改過", "MULTIPLE", 1, false);
        assertQuestion(sibling, "相鄰題目", "TEXT", 2, false);
        assertEditState(quiz, 2, 3, 2L, 1);
        assertCounts(quiz, 2, 3, 2L, 1);
    }

    @Test
    void editConcurrentReplayAlsoStoresOnlyOneOperation() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long question = seedQuestion(quiz, 1, "原題目", "TEXT", false);
        String request = body(UUID.randomUUID(), 0, "MULTIPLE", "並行重送", List.of("A", "B"));
        var replies = race(() -> edit(token, quiz, question, request), () -> edit(token, quiz, question, request));

        assertThat(replies).extracting(reply -> reply.getResponse().getStatus()).containsExactly(200, 200);
        assertThat(json.readTree(content(replies.getFirst()))).isEqualTo(json.readTree(content(replies.getLast())));
        assertEditState(quiz, 1, 2, 1L, 1);
    }

    @RepeatedTest(10)
    void editConcurrentDifferentChangesOnlyAcceptsTheCurrentVersionOnce() throws Exception {
        String ownerToken = issue(createAccount("ADMIN"));
        String superAdminToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createQuizThroughApi(ownerToken);
        long question = seedQuestion(quiz, 1, "原題目", "SINGLE", false);
        seedOption(question, 1, "A");
        seedOption(question, 2, "B");
        String first = body(UUID.randomUUID(), 0, "SINGLE", "管理者修改", List.of("B", "A"));
        String second = body(UUID.randomUUID(), 0, "MULTIPLE", "超級管理員修改", List.of("A", "C"));
        var replies = race(() -> edit(ownerToken, quiz, question, first),
                () -> edit(superAdminToken, quiz, question, second));

        assertThat(replies).extracting(reply -> reply.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        var conflict = replies.stream().filter(reply -> reply.getResponse().getStatus() == 409).findFirst().orElseThrow();
        assertThat(JsonPath.<String>read(content(conflict), "$.message")).isEqualTo("問卷版本已變更，請重新載入");
        assertEditState(quiz, 1, 2, 1L, 1);
    }

    @Test
    void editBlocksPublishedTrashedAndAnsweredQuizzes() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(owner);
        long published = createQuiz(owner, owner, 0);
        long trash = createQuiz(owner, owner, 0);
        long answered = createQuiz(owner, owner, 0);
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", published);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試作答', '0900000000', 'snapshot@example.invalid', 23, UTC_TIMESTAMP(3))
                """, answered, respondent);
        for (long quiz : List.of(published, trash, answered)) {
            long question = seedQuestion(quiz, 1, "原題目", "TEXT", false);
            edit(token, quiz, question, body(UUID.randomUUID(), 0, "TEXT", "不得寫入", null))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("僅能修改尚無填答的草稿問卷"));
            assertQuestion(question, "原題目", "TEXT", 1, false);
            assertEditState(quiz, 1, 0, 0L, 0);
        }
    }

    @Test
    void editRollbackRestoresPreviousQuestionAndOptionOrderOnDatabaseFailure() {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, Long.MAX_VALUE);
        long question = seedQuestion(quiz, 1, "原題目", "MULTIPLE", true);
        seedOption(question, 1, "A");
        seedOption(question, 2, "B");
        seedOption(question, 3, "C");
        var original = storedOptions(question);
        String request = body(UUID.randomUUID(), Long.MAX_VALUE, "SINGLE", "測試回滾", List.of("B", "A", "D"));

        assertThatThrownBy(() -> edit(token, quiz, question, request)).hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("BIGINT value is out of range");
        assertQuestion(question, "原題目", "MULTIPLE", 1, true);
        assertThat(storedOptions(question)).isEqualTo(original);
        assertEditState(quiz, 1, 3, Long.MAX_VALUE, 0);
    }

    @Test
    void deleteRequiresCurrentOwnershipOrSuperAdminAndChecksQuestionMembership() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String anotherAdmin = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        long quiz = createQuiz(creator, owner, 3);
        long first = seedQuestion(quiz, 1, "保留至管理者刪除", "TEXT", false);
        long second = seedQuestion(quiz, 2, "保留至超級管理員刪除", "TEXT", false);
        long foreignQuiz = createQuiz(owner, owner, 0);
        long foreignQuestion = seedQuestion(foreignQuiz, 1, "其他問卷題目", "TEXT", false);

        mvc.perform(delete(EDIT_PATH, quiz, first).param("operationId", UUID.randomUUID().toString()).param("version", "3"))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, anotherAdmin, member)) {
            deleteQuestion(issue(denied), quiz, first, UUID.randomUUID(), 3).andExpect(status().isForbidden());
        }
        deleteQuestion(issue(owner), quiz, foreignQuestion, UUID.randomUUID(), 3).andExpect(status().isNotFound());
        deleteQuestion(issue(superAdmin), Long.MAX_VALUE, first, UUID.randomUUID(), 3).andExpect(status().isNotFound());
        assertDeleteState(quiz, 2, 0, 3L, 0);

        deleteQuestion(issue(owner), quiz, first, UUID.randomUUID(), 3).andExpect(status().isOk());
        deleteQuestion(issue(superAdmin), quiz, second, UUID.randomUUID(), 4).andExpect(status().isOk());
        assertDeleteState(quiz, 0, 0, 5L, 2);
        assertQuestion(foreignQuestion, "其他問卷題目", "TEXT", 1, false);
        assertDeleteState(foreignQuiz, 1, 0, 0L, 0);
    }

    @Test
    void deleteCascadesOnlyItsOptionsAndPreservesOtherQuestionNumbers() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 5);
        long first = seedQuestion(quiz, 1, "保留第一題", "TEXT", true);
        long target = seedQuestion(quiz, 2, "刪除第二題", "SINGLE", false);
        long third = seedQuestion(quiz, 3, "保留第三題", "MULTIPLE", true);
        long optionA = seedOption(target, 1, "刪除甲");
        long optionB = seedOption(target, 2, "刪除乙");
        long optionC = seedOption(third, 1, "保留甲");
        long optionD = seedOption(third, 2, "保留乙");
        UUID operation = UUID.randomUUID();

        String reply = content(deleteQuestion(token, quiz, target, operation, 5)
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.id").value(target)).andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.version").value(6)).andReturn());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question WHERE id = ?", Integer.class, target)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_option WHERE id IN (?, ?)",
                Integer.class, optionA, optionB)).isZero();
        assertQuestion(first, "保留第一題", "TEXT", 1, true);
        assertQuestion(third, "保留第三題", "MULTIPLE", 3, true);
        assertThat(storedOptions(third)).containsExactly(new StoredOption(optionC, 1, "保留甲"),
                new StoredOption(optionD, 2, "保留乙"));
        readDraft(token, quiz).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(6))
                .andExpect(jsonPath("$.data.questions.length()").value(2))
                .andExpect(jsonPath("$.data.questions[0].questionNo").value(1))
                .andExpect(jsonPath("$.data.questions[1].questionNo").value(3));
        assertUtcTimes(quiz, owner, operation, JsonPath.read(reply, "$.data.updatedAt"));
        assertDeleteState(quiz, 2, 2, 6L, 1);
    }

    @Test
    void deleteRejectsAnsweredPublishedAndTrashedQuizzesAndPreservesExistingAnswers() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(owner);
        long answered = createQuiz(owner, owner, 0);
        long published = createQuiz(owner, owner, 0);
        long trash = createQuiz(owner, owner, 0);
        long answeredQuestion = seedQuestion(answered, 1, "已作答題目", "SINGLE", true);
        long selected = seedOption(answeredQuestion, 1, "已選此項");
        seedOption(answeredQuestion, 2, "另一選項");
        long differentQuestion = seedQuestion(answered, 2, "尚無個別答案", "TEXT", false);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試作答', '0900000000', 'snapshot@example.invalid', 23, UTC_TIMESTAMP(3))
                """, answered, respondent);
        long submission = jdbc.queryForObject("SELECT id FROM quiz_submission WHERE quiz_id = ? AND user_account = ?",
                Long.class, answered, respondent);
        jdbc.update("""
                INSERT INTO quiz_answer_detail (submission_id, question_id, selected_option_id) VALUES (?, ?, ?)
                """, submission, answeredQuestion, selected);
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", published);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        long publishedQuestion = seedQuestion(published, 1, "公開題目", "TEXT", false);
        long trashQuestion = seedQuestion(trash, 1, "垃圾桶題目", "TEXT", false);

        for (long question : List.of(answeredQuestion, differentQuestion)) {
            deleteQuestion(token, answered, question, UUID.randomUUID(), 0).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("僅能修改尚無填答的草稿問卷"));
        }
        deleteQuestion(token, published, publishedQuestion, UUID.randomUUID(), 0).andExpect(status().isConflict());
        deleteQuestion(token, trash, trashQuestion, UUID.randomUUID(), 0).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("""
                SELECT selected_option_id FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?
                """, Long.class, submission, answeredQuestion)).isEqualTo(selected);
        assertDeleteState(answered, 2, 2, 0L, 0);
        assertDeleteState(published, 1, 0, 0L, 0);
        assertDeleteState(trash, 1, 0, 0L, 0);
    }

    @Test
    void deleteReplayReturnsTheOriginalResultAndStaleOrChangedRequestsConflict() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 2);
        long target = seedQuestion(quiz, 1, "要刪除", "SINGLE", false);
        long sibling = seedQuestion(quiz, 2, "不能誤刪", "TEXT", false);
        seedOption(target, 1, "甲");
        seedOption(target, 2, "乙");
        UUID key = UUID.randomUUID();

        deleteQuestion(token, quiz, target, key, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertDeleteState(quiz, 2, 2, 2L, 0);

        String initial = content(deleteQuestion(token, quiz, target, key, 2).andExpect(status().isOk()).andReturn());
        String retry = content(deleteQuestion(token, quiz, target, key, 2).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(json.readTree(initial));

        deleteQuestion(token, quiz, target, UUID.randomUUID(), 3).andExpect(status().isNotFound());
        deleteQuestion(token, quiz, sibling, key, 3).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        edit(token, quiz, sibling, body(key, 3, "TEXT", "跨操作重送", null)).andExpect(status().isConflict());
        assertQuestion(sibling, "不能誤刪", "TEXT", 2, false);
        assertDeleteState(quiz, 1, 0, 3L, 1);
    }

    @Test
    void deleteSameOperationSubmittedConcurrentlyCommitsOnce() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long question = seedQuestion(quiz, 1, "並行刪除", "MULTIPLE", false);
        seedOption(question, 1, "甲");
        seedOption(question, 2, "乙");
        UUID operation = UUID.randomUUID();

        var results = race(() -> deleteQuestion(token, quiz, question, operation, 0),
                () -> deleteQuestion(token, quiz, question, operation, 0));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        assertThat(json.readTree(content(results.getFirst()))).isEqualTo(json.readTree(content(results.getLast())));
        assertDeleteState(quiz, 0, 0, 1L, 1);
    }

    @RepeatedTest(10)
    void deleteConcurrentDifferentTargetsOnlyCommitsOneChangeToTheCurrentVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createQuiz(owner, owner, 0);
        long first = seedQuestion(quiz, 1, "管理者選擇", "TEXT", false);
        long second = seedQuestion(quiz, 2, "超級管理員選擇", "TEXT", false);
        UUID firstKey = UUID.randomUUID();
        UUID secondKey = UUID.randomUUID();
        var results = race(() -> deleteQuestion(ownerToken, quiz, first, firstKey, 0),
                () -> deleteQuestion(superToken, quiz, second, secondKey, 0));

        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        var conflict = results.stream().filter(result -> result.getResponse().getStatus() == 409)
                .findFirst().orElseThrow();
        assertThat(JsonPath.<String>read(content(conflict), "$.message")).isEqualTo("問卷版本已變更，請重新載入");
        boolean firstWon = results.getFirst().getResponse().getStatus() == 200;
        long survivor = firstWon ? second : first;
        assertThat(jdbc.queryForList("SELECT id FROM question WHERE quiz_id = ?", Long.class, quiz))
                .containsExactly(survivor);
        assertThat(jdbc.queryForObject("SELECT question_no FROM question WHERE id = ?", Integer.class, survivor))
                .isEqualTo(firstWon ? 2 : 1);
        assertDeleteState(quiz, 1, 0, 1L, 1);
    }

    @Test
    void deleteRejectsInvalidOperationIdsAndVersionsWithoutWrites() throws Exception {
        String owner = createAccount("ADMIN");
        String auth = "Bearer " + issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long question = seedQuestion(quiz, 1, "驗證參數", "TEXT", false);
        String validKey = UUID.randomUUID().toString();
        mvc.perform(delete(EDIT_PATH, quiz, question).header(HttpHeaders.AUTHORIZATION, auth).param("version", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete(EDIT_PATH, quiz, question).header(HttpHeaders.AUTHORIZATION, auth)
                .param("version", "0").param("operationId", "not-a-uuid")).andExpect(status().isBadRequest());
        mvc.perform(delete(EDIT_PATH, quiz, question).header(HttpHeaders.AUTHORIZATION, auth).param("operationId", validKey))
                .andExpect(status().isBadRequest());
        for (String invalid : List.of("-1", "not-a-number")) {
            mvc.perform(delete(EDIT_PATH, quiz, question).header(HttpHeaders.AUTHORIZATION, auth)
                    .param("version", invalid).param("operationId", validKey)).andExpect(status().isBadRequest());
        }
        assertDeleteState(quiz, 1, 0, 0L, 0);
    }

    @Test
    void deleteRollbackRestoresQuestionAndOptionsWhenVersionUpdateFails() {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, Long.MAX_VALUE);
        long question = seedQuestion(quiz, 1, "驗證回滾", "MULTIPLE", true);
        long optionA = seedOption(question, 1, "甲");
        long optionB = seedOption(question, 2, "乙");

        assertThatThrownBy(() -> deleteQuestion(token, quiz, question, UUID.randomUUID(), Long.MAX_VALUE))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("BIGINT value is out of range");
        assertQuestion(question, "驗證回滾", "MULTIPLE", 1, true);
        assertThat(storedOptions(question)).containsExactly(new StoredOption(optionA, 1, "甲"),
                new StoredOption(optionB, 2, "乙"));
        assertDeleteState(quiz, 1, 2, Long.MAX_VALUE, 0);
    }

    @Test
    void reorderAllowsOnlyTheCurrentOwnerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String unrelated = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        long quiz = createQuiz(creator, owner, 3);
        long a = seedQuestion(quiz, 1, "甲題", "TEXT", false);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        String request = reorderBody(UUID.randomUUID(), 3, List.of(b, a));

        mvc.perform(put(REORDER_PATH, quiz).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, unrelated, member)) {
            reorder(issue(denied), quiz, request).andExpect(status().isForbidden());
        }
        reorder(issue(superAdmin), Long.MAX_VALUE, request).andExpect(status().isNotFound());
        assertReorderState(quiz, 2, 0, 3L, 0);

        reorder(issue(owner), quiz, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(4));
        reorder(issue(superAdmin), quiz, reorderBody(UUID.randomUUID(), 4, List.of(a, b)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(5));
        assertQuestion(a, "甲題", "TEXT", 1, false);
        assertQuestion(b, "乙題", "TEXT", 2, false);
        assertReorderState(quiz, 2, 0, 5L, 2);
    }

    @Test
    void reorderPreservesQuestionAndOptionIdsWhileChangingStoredNumbers() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 8);
        long a = seedQuestion(quiz, 1, "甲題", "SINGLE", true);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        long c = seedQuestion(quiz, 5, "丙題", "MULTIPLE", false);
        long a1 = seedOption(a, 1, "甲一");
        long a2 = seedOption(a, 2, "甲二");
        long c1 = seedOption(c, 1, "丙一");
        long c2 = seedOption(c, 2, "丙二");
        long unrelatedQuiz = createQuiz(owner, owner, 0);
        long unrelated = seedQuestion(unrelatedQuiz, 1, "其他問卷", "TEXT", false);
        UUID key = UUID.randomUUID();

        String response = content(reorder(token, quiz, reorderBody(key, 8, List.of(b, a, c)))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.quizId").value(quiz)).andExpect(jsonPath("$.data.version").value(9))
                .andExpect(jsonPath("$.data.questions.length()").value(3))
                .andExpect(jsonPath("$.data.questions[0].id").value(b))
                .andExpect(jsonPath("$.data.questions[0].questionNo").value(1))
                .andExpect(jsonPath("$.data.questions[1].id").value(a))
                .andExpect(jsonPath("$.data.questions[1].questionNo").value(2))
                .andExpect(jsonPath("$.data.questions[2].id").value(c))
                .andExpect(jsonPath("$.data.questions[2].questionNo").value(3)).andReturn());
        assertQuestion(a, "甲題", "SINGLE", 2, true);
        assertQuestion(b, "乙題", "TEXT", 1, false);
        assertQuestion(c, "丙題", "MULTIPLE", 3, false);
        assertThat(storedOptions(a)).containsExactly(new StoredOption(a1, 1, "甲一"), new StoredOption(a2, 2, "甲二"));
        assertThat(storedOptions(c)).containsExactly(new StoredOption(c1, 1, "丙一"), new StoredOption(c2, 2, "丙二"));
        assertQuestion(unrelated, "其他問卷", "TEXT", 1, false);
        assertUtcTimes(quiz, owner, key, JsonPath.read(response, "$.data.updatedAt"));
        readDraft(token, quiz).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(9))
                .andExpect(jsonPath("$.data.questions[0].id").value(b))
                .andExpect(jsonPath("$.data.questions[1].options[0].id").value(a1))
                .andExpect(jsonPath("$.data.questions[2].options[1].id").value(c2));
        assertReorderState(quiz, 3, 4, 9L, 1);
        assertReorderState(unrelatedQuiz, 1, 0, 0L, 0);
    }

    @Test
    void reorderRejectsIncompleteDuplicateForeignAndInvalidIdListsWithoutWriting() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long a = seedQuestion(quiz, 1, "甲題", "TEXT", false);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        long foreign = seedQuestion(createQuiz(owner, owner, 0), 1, "其他問卷", "TEXT", false);
        UUID key = UUID.randomUUID();

        for (List<Long> invalid : List.of(List.<Long>of(), List.of(a), List.of(a, a), List.of(a, b, a),
                List.of(a, foreign), List.of(Long.MAX_VALUE, b), List.of(0L, b),
                Arrays.asList(a, null), IntStream.rangeClosed(1, 101).mapToObj(value -> (long) value).toList())) {
            reorder(token, quiz, reorderBody(key, 0, invalid)).andExpect(status().isBadRequest());
        }
        reorder(token, quiz, "{}").andExpect(status().isBadRequest());
        reorder(token, quiz, reorderBody(key, -1, List.of(b, a))).andExpect(status().isBadRequest());
        assertQuestion(a, "甲題", "TEXT", 1, false);
        assertQuestion(b, "乙題", "TEXT", 2, false);
        assertReorderState(quiz, 2, 0, 0L, 0);

        reorder(token, quiz, reorderBody(key, 0, List.of(b, a))).andExpect(status().isOk());
        assertReorderState(quiz, 2, 0, 1L, 1);
    }

    @Test
    void reorderBlocksAnsweredPublishedAndTrashedQuizzes() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        String respondent = createAccount("MEMBER");
        long answered = createQuiz(owner, owner, 0);
        long published = createQuiz(owner, owner, 0);
        long trash = createQuiz(owner, owner, 0);
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", published);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試作答', '0900000000', 'snapshot@example.invalid', 23, UTC_TIMESTAMP(3))
                """, answered, respondent);
        for (long blocked : List.of(answered, published, trash)) {
            long a = seedQuestion(blocked, 1, "維持第一題", "TEXT", false);
            long b = seedQuestion(blocked, 2, "維持第二題", "TEXT", true);
            reorder(token, blocked, reorderBody(UUID.randomUUID(), 0, List.of(b, a)))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("僅能修改尚無填答的草稿問卷"));
            assertQuestion(a, "維持第一題", "TEXT", 1, false);
            assertQuestion(b, "維持第二題", "TEXT", 2, true);
            assertReorderState(blocked, 2, 0, 0L, 0);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_submission WHERE quiz_id = ?", Integer.class,
                answered)).isEqualTo(1);
    }

    @Test
    void reorderReplayReturnsOriginalResultAndStaleOrDifferentRequestsConflict() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 4);
        long a = seedQuestion(quiz, 1, "甲題", "TEXT", false);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        UUID key = UUID.randomUUID();
        reorder(token, quiz, reorderBody(key, 3, List.of(b, a))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertReorderState(quiz, 2, 0, 4L, 0);

        String request = reorderBody(key, 4, List.of(b, a));
        String result = content(reorder(token, quiz, request).andExpect(status().isOk()).andReturn());
        String replay = content(reorder(token, quiz, request).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(replay)).isEqualTo(json.readTree(result));
        reorder(token, quiz, reorderBody(key, 4, List.of(a, b))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        reorder(token, quiz, reorderBody(UUID.randomUUID(), 4, List.of(a, b))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        deleteQuestion(token, quiz, a, key, 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        assertQuestion(a, "甲題", "TEXT", 2, false);
        assertQuestion(b, "乙題", "TEXT", 1, false);
        assertReorderState(quiz, 2, 0, 5L, 1);
    }

    @Test
    void reorderConcurrentReplayCommitsJustOneVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, 0);
        long a = seedQuestion(quiz, 1, "甲題", "TEXT", false);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        String request = reorderBody(UUID.randomUUID(), 0, List.of(b, a));

        var results = race(() -> reorder(token, quiz, request), () -> reorder(token, quiz, request));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        assertThat(json.readTree(content(results.getFirst()))).isEqualTo(json.readTree(content(results.getLast())));
        assertQuestion(a, "甲題", "TEXT", 2, false);
        assertQuestion(b, "乙題", "TEXT", 1, false);
        assertReorderState(quiz, 2, 0, 1L, 1);
    }

    @RepeatedTest(10)
    void reorderConcurrentChangesAcceptOnlyOneOrderForTheSameVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String adminToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createQuiz(owner, owner, 0);
        long a = seedQuestion(quiz, 1, "甲題", "TEXT", false);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        long c = seedQuestion(quiz, 3, "丙題", "TEXT", false);
        var firstOrder = List.of(b, c, a);
        var secondOrder = List.of(c, a, b);
        String first = reorderBody(UUID.randomUUID(), 0, firstOrder);
        String second = reorderBody(UUID.randomUUID(), 0, secondOrder);

        var results = race(() -> reorder(ownerToken, quiz, first), () -> reorder(adminToken, quiz, second));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        boolean firstWon = results.getFirst().getResponse().getStatus() == 200;
        var conflict = firstWon ? results.getLast() : results.getFirst();
        assertThat(JsonPath.<String>read(content(conflict), "$.message")).isEqualTo("問卷版本已變更，請重新載入");
        assertThat(jdbc.queryForList("SELECT id FROM question WHERE quiz_id = ? ORDER BY question_no",
                Long.class, quiz)).containsExactlyElementsOf(firstWon ? firstOrder : secondOrder);
        assertReorderState(quiz, 3, 0, 1L, 1);
    }

    @Test
    void reorderRollbackRestoresThePreviousNumbersOnDatabaseFailure() {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createQuiz(owner, owner, Long.MAX_VALUE);
        long a = seedQuestion(quiz, 1, "甲題", "SINGLE", true);
        long b = seedQuestion(quiz, 2, "乙題", "TEXT", false);
        long optionA = seedOption(a, 1, "甲一");
        long optionB = seedOption(a, 2, "甲二");
        String request = reorderBody(UUID.randomUUID(), Long.MAX_VALUE, List.of(b, a));

        assertThatThrownBy(() -> reorder(token, quiz, request)).hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("BIGINT value is out of range");
        assertQuestion(a, "甲題", "SINGLE", 1, true);
        assertQuestion(b, "乙題", "TEXT", 2, false);
        assertThat(storedOptions(a)).containsExactly(new StoredOption(optionA, 1, "甲一"),
                new StoredOption(optionB, 2, "甲二"));
        assertReorderState(quiz, 2, 2, Long.MAX_VALUE, 0);
    }

    @Test
    void publishAllowsOnlyTheCurrentOwnerAndSuperAdmin() throws Exception {
        String formerOwner = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        long ownerQuiz = createPublishableQuiz(formerOwner, owner, 3);
        long adminQuiz = createPublishableQuiz(owner, owner, 0);
        UUID operation = UUID.randomUUID();

        mvc.perform(post(PUBLISH_PATH, ownerQuiz).contentType(MediaType.APPLICATION_JSON)
                .content(publishBody(operation, 3))).andExpect(status().isUnauthorized());
        for (String denied : List.of(formerOwner, outsider, member)) {
            publish(issue(denied), ownerQuiz, operation, 3).andExpect(status().isForbidden());
        }
        publish(issue(owner), Long.MAX_VALUE, operation, 3).andExpect(status().isNotFound());
        assertPublishState(ownerQuiz, false, 3, 0);

        publish(issue(owner), ownerQuiz, operation, 3).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(ownerQuiz))
                .andExpect(jsonPath("$.data.published").value(true))
                .andExpect(jsonPath("$.data.version").value(4));
        publish(issue(superAdmin), adminQuiz, operation, 0).andExpect(status().isOk());
        assertPublishState(ownerQuiz, true, 4, 1);
        assertPublishState(adminQuiz, true, 1, 1);
    }

    @Test
    void publishChecksQuestionCountAndAllowsAllThreeTypes() throws Exception {
        String account = createAccount("ADMIN");
        String token = issue(account);
        long quiz = createQuiz(account, account, 0);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(quiz, today, today);
        UUID operation = UUID.randomUUID();
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest());
        assertPublishState(quiz, false, 0, 0);

        long single = seedQuestion(quiz, 1, "單選", "SINGLE", true);
        seedOption(single, 1, "甲");
        seedOption(single, 2, "乙");
        long multiple = seedQuestion(quiz, 2, "多選", "MULTIPLE", false);
        for (int i = 1; i <= 30; i++) {
            seedOption(multiple, i, "選項 " + i);
        }
        for (int i = 3; i <= 101; i++) {
            seedQuestion(quiz, i, "文字題 " + i, "TEXT", false);
        }
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest());
        assertPublishState(quiz, false, 0, 0);

        jdbc.update("DELETE FROM question WHERE quiz_id = ? AND question_no = 101", quiz);
        publish(token, quiz, operation, 0).andExpect(status().isOk());
        assertPublishState(quiz, true, 1, 1);
        assertQuestionAndOptionCounts(quiz, 100, 32, 1);
    }

    @Test
    void publishRejectsExpiredDatesButAllowsUpcomingAndCurrentlyOpenDates() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        long expired = createPublishableQuiz(owner, owner, 0);
        setQuizDates(expired, today.minusDays(3), today.minusDays(1));
        publish(token, expired, UUID.randomUUID(), 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("問卷截止日期已過"));
        assertPublishState(expired, false, 0, 0);

        long upcoming = createPublishableQuiz(owner, owner, 0);
        setQuizDates(upcoming, today.plusDays(2), today.plusDays(3));
        publish(token, upcoming, UUID.randomUUID(), 0).andExpect(status().isOk());
        assertPublishState(upcoming, true, 1, 1);

        long open = createPublishableQuiz(owner, owner, 0);
        setQuizDates(open, today.minusDays(2), today.plusDays(1));
        publish(token, open, UUID.randomUUID(), 0).andExpect(status().isOk());
        assertPublishState(open, true, 1, 1);
    }

    @Test
    void publishRevalidatesPersistedChoicesAndRejectsOptionsOnTextQuestions() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishableQuiz(owner, owner, 0);
        long question = seedQuestion(quiz, 2, "選擇題", "MULTIPLE", false);
        seedOption(question, 1, "甲");
        UUID operation = UUID.randomUUID();
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest());
        seedOption(question, 2, "  甲  ");
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("第 2 題：選項文字不能重複"));
        jdbc.update("UPDATE question_option SET option_text = '  ' WHERE question_id = ? AND option_no = 2", question);
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest());
        jdbc.update("UPDATE question_option SET option_text = '乙' WHERE question_id = ? AND option_no = 2", question);
        for (int i = 3; i <= 31; i++) {
            seedOption(question, i, "選項 " + i);
        }
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest());
        jdbc.update("DELETE FROM question_option WHERE question_id = ? AND option_no = 31", question);

        long text = seedQuestion(quiz, 3, "文字題", "TEXT", false);
        long option = seedOption(text, 1, "不可附加的選項");
        publish(token, quiz, operation, 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("第 3 題：文字題不能有選項"));
        assertPublishState(quiz, false, 0, 0);

        jdbc.update("DELETE FROM question_option WHERE id = ?", option);
        publish(token, quiz, operation, 0).andExpect(status().isOk());
        assertPublishState(quiz, true, 1, 1);
    }

    @Test
    void publishRejectsTrashAndRequiresCurrentVersionAndReplaysOnlyTheSameRequest() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishableQuiz(owner, owner, 5);
        long trashed = createPublishableQuiz(owner, owner, 0);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trashed);
        UUID operation = UUID.randomUUID();
        publish(token, trashed, operation, 0).andExpect(status().isConflict());
        assertPublishState(trashed, false, 0, 0);

        publish(token, quiz, operation, 4).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertPublishState(quiz, false, 5, 0);

        String first = content(publish(token, quiz, operation, 5).andExpect(status().isOk()).andReturn());
        String retry = content(publish(token, quiz, operation, 5).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(json.readTree(first));
        assertUtcTimes(quiz, owner, operation, JsonPath.read(first, "$.data.updatedAt"));
        publish(token, quiz, operation, 6).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        publish(token, quiz, UUID.randomUUID(), 6).andExpect(status().isConflict());
        assertPublishState(quiz, true, 6, 1);
    }

    @Test
    void publishConcurrentSameOperationOnlyIncrementsOneVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishableQuiz(owner, owner, 8);
        UUID operation = UUID.randomUUID();

        var results = race(() -> publish(token, quiz, operation, 8), () -> publish(token, quiz, operation, 8));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        assertThat(json.readTree(content(results.getFirst()))).isEqualTo(json.readTree(content(results.getLast())));
        assertPublishState(quiz, true, 9, 1);
    }

    @RepeatedTest(5)
    void publishConcurrentOwnerAndSuperAdminOnlyAcceptOneCurrentVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createPublishableQuiz(owner, owner, 4);

        var results = race(() -> publish(ownerToken, quiz, UUID.randomUUID(), 4),
                () -> publish(superToken, quiz, UUID.randomUUID(), 4));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        assertPublishState(quiz, true, 5, 1);
    }

    @Test
    void publishFailureLeavesFlagVersionAndOperationUnchanged() {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishableQuiz(owner, owner, Long.MAX_VALUE);
        assertThatThrownBy(() -> publish(token, quiz, UUID.randomUUID(), Long.MAX_VALUE))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("BIGINT value is out of range");
        assertPublishState(quiz, false, Long.MAX_VALUE, 0);
    }

    private long createPublishableQuiz(String creator, String owner, long version) {
        long quiz = createQuiz(creator, owner, version);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(quiz, today, today.plusDays(1));
        seedQuestion(quiz, 1, "文字題", "TEXT", false);
        return quiz;
    }

    private void setQuizDates(long quiz, LocalDate start, LocalDate end) {
        jdbc.update("UPDATE quiz SET start_date = ?, end_date = ? WHERE id = ?", start, end, quiz);
    }

    private ResultActions publish(String token, long quiz, UUID operation, long version) throws Exception {
        return mvc.perform(post(PUBLISH_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(publishBody(operation, version)));
    }

    private String publishBody(UUID operation, long version) {
        return json.writeValueAsString(Map.of("operationId", operation, "version", version));
    }

    private void assertPublishState(long quiz, boolean published, long version, int operationCount) {
        assertThat(jdbc.queryForObject("SELECT is_published FROM quiz WHERE id = ?", Boolean.class, quiz))
                .isEqualTo(published);
        assertThat(jdbc.queryForObject("SELECT version FROM quiz WHERE id = ?", Long.class, quiz)).isEqualTo(version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'PUBLISH'
                """, Integer.class, quiz)).isEqualTo(operationCount);
    }

    @Test
    void unpublishAllowsOnlyTheCurrentOwnerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        long ownerQuiz = createPublishedQuiz(creator, owner, 3);
        long adminQuiz = createPublishedQuiz(creator, owner, 0);
        UUID operation = UUID.randomUUID();

        mvc.perform(post(UNPUBLISH_PATH, ownerQuiz).contentType(MediaType.APPLICATION_JSON)
                .content(publishBody(operation, 3))).andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            unpublish(issue(denied), ownerQuiz, operation, 3).andExpect(status().isForbidden());
        }
        unpublish(issue(owner), Long.MAX_VALUE, operation, 3).andExpect(status().isNotFound());
        assertUnpublishState(ownerQuiz, true, 3, 0);

        unpublish(issue(owner), ownerQuiz, operation, 3).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(ownerQuiz))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.version").value(4));
        unpublish(issue(superAdmin), adminQuiz, operation, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.published").value(false));
        assertUnpublishState(ownerQuiz, false, 4, 1);
        assertUnpublishState(adminQuiz, false, 1, 1);
    }

    @Test
    void unpublishPreservesSubmissionsAndBothKindsOfAnswerDetails() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        long quiz = createPublishableQuiz(owner, owner, 6);
        long textQuestion = jdbc.queryForObject("SELECT id FROM question WHERE quiz_id = ?", Long.class, quiz);
        long choiceQuestion = seedQuestion(quiz, 2, "單選題", "SINGLE", true);
        long selected = seedOption(choiceQuestion, 1, "已選的答案");
        seedOption(choiceQuestion, 2, "另一個答案");
        publish(issue(owner), quiz, UUID.randomUUID(), 6).andExpect(status().isOk());
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試作答', '0900000000', 'snapshot@example.invalid', 23, UTC_TIMESTAMP(3))
                """, quiz, respondent);
        String submissions = "SELECT * FROM quiz_submission WHERE quiz_id = ? ORDER BY id";
        String details = "SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id";
        long submission = jdbc.queryForObject("SELECT id FROM quiz_submission WHERE quiz_id = ?", Long.class, quiz);
        jdbc.update("INSERT INTO quiz_answer_detail (submission_id, question_id, answer_text) VALUES (?, ?, ?)",
                submission, textQuestion, "原有文字答案");
        jdbc.update("INSERT INTO quiz_answer_detail (submission_id, question_id, selected_option_id) VALUES (?, ?, ?)",
                submission, choiceQuestion, selected);
        var submissionsBefore = jdbc.queryForList(submissions, quiz);
        var detailsBefore = jdbc.queryForList(details, submission);
        assertThat(submissionsBefore).hasSize(1);
        assertThat(detailsBefore).hasSize(2);

        UUID operation = UUID.randomUUID();
        String response = content(unpublish(issue(owner), quiz, operation, 7).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.published").value(false)).andReturn());
        assertUnpublishState(quiz, false, 8, 1);
        assertUtcTimes(quiz, owner, operation, JsonPath.read(response, "$.data.updatedAt"));
        assertThat(jdbc.queryForList(submissions, quiz)).isEqualTo(submissionsBefore);
        assertThat(jdbc.queryForList(details, submission)).isEqualTo(detailsBefore);
    }

    @Test
    void unpublishRejectsStaleVersionsAndReplaysOnlyTheIdenticalOperation() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishedQuiz(owner, owner, 5);
        long trash = createPublishedQuiz(owner, owner, 0);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        UUID operation = UUID.randomUUID();

        unpublish(token, trash, operation, 0).andExpect(status().isConflict());
        assertUnpublishState(trash, true, 0, 0);
        unpublish(token, quiz, operation, 4).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertUnpublishState(quiz, true, 5, 0);

        String original = content(unpublish(token, quiz, operation, 5).andExpect(status().isOk()).andReturn());
        String retry = content(unpublish(token, quiz, operation, 5).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(json.readTree(original));
        unpublish(token, quiz, operation, 6).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        publish(token, quiz, operation, 6).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        unpublish(token, quiz, UUID.randomUUID(), 6).andExpect(status().isConflict());
        assertUnpublishState(quiz, false, 6, 1);
    }

    @Test
    void unpublishConcurrentSameOperationIncrementsTheVersionOnce() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishedQuiz(owner, owner, 8);
        UUID operation = UUID.randomUUID();

        var results = race(() -> unpublish(token, quiz, operation, 8), () -> unpublish(token, quiz, operation, 8));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        assertThat(json.readTree(content(results.getFirst()))).isEqualTo(json.readTree(content(results.getLast())));
        assertUnpublishState(quiz, false, 9, 1);
    }

    private long createPublishedQuiz(String creator, String owner, long version) {
        long quiz = createPublishableQuiz(creator, owner, version);
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", quiz);
        return quiz;
    }

    private ResultActions unpublish(String token, long quiz, UUID operation, long version) throws Exception {
        return mvc.perform(post(UNPUBLISH_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(publishBody(operation, version)));
    }

    private void assertUnpublishState(long quiz, boolean published, long version, int operationCount) {
        assertThat(jdbc.queryForObject("SELECT is_published FROM quiz WHERE id = ?", Boolean.class, quiz))
                .isEqualTo(published);
        assertThat(jdbc.queryForObject("SELECT version FROM quiz WHERE id = ?", Long.class, quiz)).isEqualTo(version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'UNPUBLISH'
                """, Integer.class, quiz)).isEqualTo(operationCount);
    }

    @Test
    void answerableDirectoryUsesTaipeiDatesAndExcludesUnavailableOrOwnQuizzes() throws Exception {
        String actor = createAccount("SUPER_ADMIN");
        String other = createAccount("ADMIN");
        LocalDate today = LocalDate.of(2027, 6, 2);

        long startsToday = createAnswerableQuiz(other, other, today, today.plusDays(1));
        long endsToday = createAnswerableQuiz(other, other, today.minusDays(1), today);
        long singleDay = createAnswerableQuiz(other, other, today, today);
        long draft = createPublishableQuiz(other, other, 0);
        setQuizDates(draft, today, today);
        createAnswerableQuiz(other, other, today.plusDays(1), today.plusDays(2));
        createAnswerableQuiz(other, other, today.minusDays(2), today.minusDays(1));

        long trash = createAnswerableQuiz(other, other, today, today);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", other, trash);
        createAnswerableQuiz(actor, other, today, today);
        createAnswerableQuiz(other, actor, today, today);

        String response = content(answerableDirectory(issue(actor), null).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.totalItems").value(3))
                .andExpect(jsonPath("$.data.items[0].startDate").value(today.toString()))
                .andExpect(jsonPath("$.data.items[0].endDate").value(today.toString()))
                .andExpect(jsonPath("$.data.items[0].shareCode").value(shareCode(singleDay)))
                .andExpect(jsonPath("$.data.items[1].endDate").value(today.toString()))
                .andExpect(jsonPath("$.data.items[2].startDate").value(today.toString())).andReturn());
        assertThat(quizDirectoryIds(response)).containsExactly(singleDay, endsToday, startsToday);
    }

    @Test
    void answerableDirectoryPaginatesAndSortsByDeadlineThenDescendingId() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        LocalDate today = LocalDate.of(2027, 6, 2);
        var closesEarlier = new ArrayList<Long>();
        var closesLater = new ArrayList<Long>();
        for (int i = 0; i < 23; i++) {
            boolean earlier = i % 2 == 0;
            long quiz = createAnswerableQuiz(owner, owner, today.minusDays(1), earlier ? today : today.plusDays(1));
            (earlier ? closesEarlier : closesLater).add(quiz);
        }
        var expected = new ArrayList<>(closesEarlier.reversed());
        expected.addAll(closesLater.reversed());
        assertAnswerableDirectoryPage(token, null, 1, expected.subList(0, 10));
        assertAnswerableDirectoryPage(token, "2", 2, expected.subList(10, 20));
        assertAnswerableDirectoryPage(token, "3", 3, expected.subList(20, 23));
        assertAnswerableDirectoryPage(token, "4", 4, List.of());
        assertAnswerableDirectoryPage(token, "2147483647", Integer.MAX_VALUE, List.of());
    }

    @Test
    void answerableDirectoryFlagsOnlyTheSignedInUsersOwnSubmissions() throws Exception {
        String owner = createAccount("ADMIN");
        String first = createAccount("MEMBER");
        String second = createAccount("ADMIN");
        LocalDate today = LocalDate.of(2027, 6, 2);
        long neither = createAnswerableQuiz(owner, owner, today, today);
        long firstOnly = createAnswerableQuiz(owner, owner, today, today);
        long secondOnly = createAnswerableQuiz(owner, owner, today, today);
        long both = createAnswerableQuiz(owner, owner, today, today);
        seedOwnSubmission(firstOnly, first);
        seedOwnSubmission(secondOnly, second);
        seedOwnSubmission(both, first);
        seedOwnSubmission(both, second);

        assertThat(answerableSubmissionFlags(issue(first)))
                .isEqualTo(Map.of(neither, false, firstOnly, true, secondOnly, false, both, true));
        assertThat(answerableSubmissionFlags(issue(second)))
                .isEqualTo(Map.of(neither, false, firstOnly, false, secondOnly, true, both, true));
    }

    @Test
    void answerableDirectoryRejectsInvalidPagesAndReturnsEmptyMetadataWhenNoQuizzesQualify() throws Exception {
        String token = issue(createAccount("MEMBER"));
        for (String invalid : List.of("0", "-1", "text", "1.5", "2147483648")) {
            answerableDirectory(token, invalid).andExpect(status().isBadRequest())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.message").value("頁碼須為大於或等於 1 的整數"));
        }
        answerableDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    @Test
    void answerableDirectoryRequiresActiveVerifiedLogin() throws Exception {
        String unverified = createAccount("MEMBER");
        String suspended = createAccount("MEMBER");
        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", unverified);
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", suspended);

        mvc.perform(get("/api/quizzes")).andExpect(status().isUnauthorized());
        for (String token : List.of("invalid.jwt", issue(unverified), issue(suspended))) {
            answerableDirectory(token, null).andExpect(status().isUnauthorized());
        }
    }

    private long createAnswerableQuiz(String creator, String owner, LocalDate starts, LocalDate ends) {
        long quiz = createPublishedQuiz(creator, owner, 0);
        setQuizDates(quiz, starts, ends);
        return quiz;
    }

    private void assertAnswerableDirectoryPage(String token, String requestedPage, int page, List<Long> expected)
            throws Exception {
        String response = content(answerableDirectory(token, requestedPage).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(23))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(expected.size())).andReturn());
        assertThat(quizDirectoryIds(response)).containsExactlyElementsOf(expected);
    }

    private Map<Long, Boolean> answerableSubmissionFlags(String token) throws Exception {
        String response = content(answerableDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(4)).andReturn());
        var flags = new HashMap<Long, Boolean>();
        for (var item : json.readTree(response).get("data").get("items")) {
            assertThat(item.get("hasSubmitted").isBoolean()).isTrue();
            assertThat(item.has("submissionId")).isFalse();
            assertThat(item.has("userAccount")).isFalse();
            flags.put(item.get("id").asLong(), item.get("hasSubmitted").asBoolean());
        }
        return flags;
    }

    private ResultActions answerableDirectory(String token, String page) throws Exception {
        var request = get("/api/quizzes").header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (page != null) {
            request.queryParam("page", page);
        }

        // 00:10 in Taipei is still the previous calendar day in UTC.
        ZoneId taipei = ZoneId.of("Asia/Taipei");
        Instant instant = Instant.parse("2027-06-01T16:10:00Z");
        LocalDate taipeiDate = LocalDate.ofInstant(instant, taipei);
        LocalDate utcDate = LocalDate.ofInstant(instant, ZoneOffset.UTC);
        try (var dates = mockStatic(LocalDate.class, CALLS_REAL_METHODS)) {
            dates.when(() -> LocalDate.now(taipei)).thenReturn(taipeiDate);
            dates.when(() -> LocalDate.now(ZoneOffset.UTC)).thenReturn(utcDate);
            dates.when(() -> LocalDate.now()).thenReturn(utcDate);
            return mvc.perform(request);
        }
    }

    @Test
    void answerFormRequiresAValidLoginAndChecksFillEligibility() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        String otherAdmin = createAccount("ADMIN");
        String otherSuperAdmin = createAccount("SUPER_ADMIN");
        String suspended = createAccount("MEMBER");
        String unverified = createAccount("MEMBER");
        long quiz = createPublishedQuiz(creator, owner, 4);
        String shareCode = shareCode(quiz);
        String suspendedToken = issue(suspended);
        String unverifiedToken = issue(unverified);
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", suspended);
        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", unverified);

        mvc.perform(get(FORM_PATH, shareCode)).andExpect(status().isUnauthorized());
        readAnswerForm("invalid", shareCode).andExpect(status().isUnauthorized());
        readAnswerForm(suspendedToken, shareCode).andExpect(status().isUnauthorized());
        readAnswerForm(unverifiedToken, shareCode).andExpect(status().isUnauthorized());
        readAnswerForm(issue(creator), shareCode).andExpect(status().isForbidden());
        readAnswerForm(issue(owner), shareCode).andExpect(status().isForbidden());

        for (String eligible : List.of(member, otherAdmin, otherSuperAdmin)) {
            readAnswerForm(issue(eligible), shareCode).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.data.id").value(quiz))
                    .andExpect(jsonPath("$.data.version").value(4));
        }
    }

    @Test
    void answerFormHidesUnknownDraftUpcomingClosedAndTrashedQuizzes() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        long draft = createPublishableQuiz(owner, owner, 0);
        long upcoming = createPublishedQuiz(owner, owner, 0);
        long closed = createPublishedQuiz(owner, owner, 0);
        long trash = createPublishedQuiz(owner, owner, 0);
        setQuizDates(upcoming, today.plusDays(1), today.plusDays(2));
        setQuizDates(closed, today.minusDays(2), today.minusDays(1));
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);

        for (String unavailable : List.of(UUID.randomUUID().toString(), shareCode(draft), shareCode(upcoming),
                shareCode(closed), shareCode(trash))) {
            readAnswerForm(token, unavailable).andExpect(status().isNotFound())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
    }

    @Test
    void answerFormIncludesBothTaipeiCalendarBoundariesAndSingleDayQuizzes() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        long openingToday = createPublishedQuiz(owner, owner, 0);
        long closingToday = createPublishedQuiz(owner, owner, 0);
        long singleDay = createPublishedQuiz(owner, owner, 0);
        setQuizDates(openingToday, today, today.plusDays(1));
        setQuizDates(closingToday, today.minusDays(1), today);
        setQuizDates(singleDay, today, today);

        readAnswerForm(token, shareCode(openingToday)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.startDate").value(today.toString()));
        readAnswerForm(token, shareCode(closingToday)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.endDate").value(today.toString()));
        readAnswerForm(token, shareCode(singleDay)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.startDate").value(today.toString()))
                .andExpect(jsonPath("$.data.endDate").value(today.toString()));
    }

    @Test
    void answerFormReturnsStoredVersionAndOrdersQuestionsAndOptionsByNumber() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createQuiz(owner, owner, 17);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(quiz, today.minusDays(1), today.plusDays(1));
        long text = seedQuestion(quiz, 5, "文字題", "TEXT", false);
        long choice = seedQuestion(quiz, 2, "單選題", "SINGLE", true);
        long later = seedOption(choice, 4, "後面的選項");
        long earlier = seedOption(choice, 1, "前面的選項");
        publish(issue(owner), quiz, UUID.randomUUID(), 17).andExpect(status().isOk());

        readAnswerForm(token, shareCode(quiz)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(quiz))
                .andExpect(jsonPath("$.data.title").value("題目測試"))
                .andExpect(jsonPath("$.data.description").value("測試說明"))
                .andExpect(jsonPath("$.data.version").value(18))
                .andExpect(jsonPath("$.data.createdBy").doesNotExist())
                .andExpect(jsonPath("$.data.ownerAccount").doesNotExist())
                .andExpect(jsonPath("$.data.questions.length()").value(2))
                .andExpect(jsonPath("$.data.questions[0].id").value(choice))
                .andExpect(jsonPath("$.data.questions[0].questionNo").value(2))
                .andExpect(jsonPath("$.data.questions[0].type").value("SINGLE"))
                .andExpect(jsonPath("$.data.questions[0].required").value(true))
                .andExpect(jsonPath("$.data.questions[0].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[0].options[0].id").value(earlier))
                .andExpect(jsonPath("$.data.questions[0].options[0].optionNo").value(1))
                .andExpect(jsonPath("$.data.questions[0].options[0].text").value("前面的選項"))
                .andExpect(jsonPath("$.data.questions[0].options[1].id").value(later))
                .andExpect(jsonPath("$.data.questions[0].options[1].optionNo").value(4))
                .andExpect(jsonPath("$.data.questions[1].id").value(text))
                .andExpect(jsonPath("$.data.questions[1].questionNo").value(5))
                .andExpect(jsonPath("$.data.questions[1].title").value("文字題"))
                .andExpect(jsonPath("$.data.questions[1].type").value("TEXT"))
                .andExpect(jsonPath("$.data.questions[1].options").isEmpty());
    }

    @Test
    void answerFormBecomesUnavailableOnUnpublishAndUsesLatestVersionAfterRepublish() throws Exception {
        String owner = createAccount("ADMIN");
        String managerToken = issue(owner);
        String memberToken = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 6);
        String shareCode = shareCode(quiz);

        readAnswerForm(memberToken, shareCode).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(6));
        unpublish(managerToken, quiz, UUID.randomUUID(), 6).andExpect(status().isOk());
        readAnswerForm(memberToken, shareCode).andExpect(status().isNotFound());
        publish(managerToken, quiz, UUID.randomUUID(), 7).andExpect(status().isOk());
        readAnswerForm(memberToken, shareCode).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(8));
    }

    private String shareCode(long quizId) {
        return jdbc.queryForObject("SELECT share_code FROM quiz WHERE id = ?", String.class, quizId);
    }

    private ResultActions readAnswerForm(String token, String shareCode) throws Exception {
        return mvc.perform(get(FORM_PATH, shareCode).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void submitAnswersRequiresLoginAndRejectsCreatorAndCurrentManager() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        String suspended = createAccount("MEMBER");
        String unverified = createAccount("MEMBER");
        long quiz = createPublishedQuiz(creator, owner, 3);
        String code = shareCode(quiz);
        String request = submissionBody(UUID.randomUUID(), 3, List.of());
        String suspendedToken = issue(suspended);
        String unverifiedToken = issue(unverified);
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", suspended);
        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", unverified);

        mvc.perform(post(SUBMIT_PATH, code).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());
        submitAnswers(suspendedToken, code, request).andExpect(status().isUnauthorized());
        submitAnswers(unverifiedToken, code, request).andExpect(status().isUnauthorized());
        submitAnswers(issue(creator), code, request).andExpect(status().isForbidden());
        submitAnswers(issue(owner), code, request).andExpect(status().isForbidden());
        assertSubmissionState(quiz, 0, 0, 0);

        submitAnswers(issue(member), code, request).andExpect(status().isCreated());
        submitAnswers(issue(createAccount("ADMIN")), code, request).andExpect(status().isCreated());
        assertSubmissionState(quiz, 2, 0, 2);
    }

    @Test
    void submitAnswersChecksTaipeiDateBoundariesPublicationAndVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        long draft = createPublishableQuiz(owner, owner, 0);
        long future = createPublishedQuiz(owner, owner, 0);
        long expired = createPublishedQuiz(owner, owner, 0);
        long trash = createPublishedQuiz(owner, owner, 0);
        setQuizDates(future, today.plusDays(1), today.plusDays(2));
        setQuizDates(expired, today.minusDays(2), today.minusDays(1));
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, trash);
        String inactive = submissionBody(UUID.randomUUID(), 0, List.of());
        for (long quiz : List.of(draft, future, expired, trash)) {
            submitAnswers(token, shareCode(quiz), inactive).andExpect(status().isNotFound());
            assertSubmissionState(quiz, 0, 0, 0);
        }
        submitAnswers(token, UUID.randomUUID().toString(), inactive).andExpect(status().isNotFound());

        long singleDay = createPublishedQuiz(owner, owner, 5);
        setQuizDates(singleDay, today, today);
        UUID operation = UUID.randomUUID();
        submitAnswers(token, shareCode(singleDay), submissionBody(operation, 4, List.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertSubmissionState(singleDay, 0, 0, 0);
        submitAnswers(token, shareCode(singleDay), submissionBody(operation, 5, List.of()))
                .andExpect(status().isCreated());
        assertSubmissionState(singleDay, 1, 0, 1);
    }

    @Test
    void submitAnswersPersistsAllTypesWithPersonalSnapshotsAndUtcReceipt() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(owner, owner, 7);
        long single = seedQuestion(quiz, 2, "單選", "SINGLE", true);
        long singleChosen = seedOption(single, 1, "甲");
        long multiple = seedQuestion(quiz, 3, "多選", "MULTIPLE", true);
        long optionA = seedOption(multiple, 1, "甲");
        long optionB = seedOption(multiple, 2, "乙");
        long text = seedQuestion(quiz, 4, "文字", "TEXT", true);
        long optional = seedQuestion(quiz, 5, "選填文字", "TEXT", false);
        String preserved = "  第一行\n第二行  ";
        String request = submissionBody(UUID.randomUUID(), 7, List.of(
                choiceAnswer(single, singleChosen), choiceAnswer(multiple, optionB, optionA),
                textAnswer(text, preserved), textAnswer(optional, " \n ")));

        String response = content(submitAnswers(issue(respondent), shareCode(quiz), request)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.version").value(7)).andReturn());
        long submission = JsonPath.<Number>read(response, "$.data.submissionId").longValue();
        var main = jdbc.queryForMap("""
                SELECT user_account, name_snapshot, phone_snapshot, email_snapshot, age_snapshot,
                       DATE_FORMAT(submit_time, '%Y-%m-%dT%H:%i:%s') AS stored_submitted_at
                FROM quiz_submission WHERE id = ? AND quiz_id = ?
                """, submission, quiz);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        assertThat(main).containsEntry("user_account", respondent).containsEntry("name_snapshot", "題目測試")
                .containsEntry("phone_snapshot", "0900000000").containsEntry("email_snapshot", respondent + "@example.invalid");
        assertThat(((Number) main.get("age_snapshot")).intValue())
                .isEqualTo(Period.between(LocalDate.of(2000, 1, 1), today).getYears());
        assertThat(Instant.parse(JsonPath.read(response, "$.data.submittedAt")))
                .isEqualTo(LocalDateTime.parse((String) main.get("stored_submitted_at")).toInstant(ZoneOffset.UTC));
        assertThat(jdbc.queryForList("""
                SELECT selected_option_id FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?
                """, Long.class, submission, single)).containsExactly(singleChosen);
        assertThat(jdbc.queryForList("""
                SELECT selected_option_id FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?
                """, Long.class, submission, multiple)).containsExactlyInAnyOrder(optionA, optionB);
        assertThat(jdbc.queryForObject("""
                SELECT answer_text FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?
                """, String.class, submission, text)).isEqualTo(preserved);
        assertSubmissionState(quiz, 1, 4, 1);
        assertThat(jdbc.queryForObject("SELECT version FROM quiz WHERE id = ?", Long.class, quiz)).isEqualTo(7L);
    }

    @Test
    void submitAnswersRejectsMissingRequiredInvalidChoiceAndForeignQuestions() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 0);
        long single = seedQuestion(quiz, 2, "單選", "SINGLE", true);
        long a = seedOption(single, 1, "甲");
        long b = seedOption(single, 2, "乙");
        long multiple = seedQuestion(quiz, 3, "多選", "MULTIPLE", true);
        long c = seedOption(multiple, 1, "丙");
        long text = seedQuestion(quiz, 4, "文字", "TEXT", true);
        long otherQuiz = createPublishedQuiz(owner, owner, 0);
        long foreignQuestion = seedQuestion(otherQuiz, 2, "別份問卷", "TEXT", false);
        String code = shareCode(quiz);
        UUID operation = UUID.randomUUID();

        for (var invalid : List.of(
                List.of(choiceAnswer(multiple, c), textAnswer(text, "答")),
                List.of(choiceAnswer(single, a), textAnswer(text, "答")),
                List.of(choiceAnswer(single, a), choiceAnswer(multiple, c), textAnswer(text, " \n ")),
                List.of(choiceAnswer(single, a, b), choiceAnswer(multiple, c), textAnswer(text, "答")),
                List.of(choiceAnswer(single, c), choiceAnswer(multiple, c), textAnswer(text, "答")),
                List.of(choiceAnswer(single, a), choiceAnswer(multiple, c, c), textAnswer(text, "答")),
                List.of(choiceAnswer(single, a), choiceAnswer(multiple, c), choiceAnswer(text, c)),
                List.of(choiceAnswer(single, a), textAnswer(multiple, "選擇題文字"), textAnswer(text, "答")),
                List.of(choiceAnswer(single, a), choiceAnswer(single, b), choiceAnswer(multiple, c), textAnswer(text, "答")),
                List.of(choiceAnswer(single, a), choiceAnswer(multiple, c), textAnswer(text, "答"),
                        textAnswer(foreignQuestion, "別份問卷答案")),
                List.of(choiceAnswer(single, a), choiceAnswer(multiple, c), textAnswer(text, "🎯".repeat(2001))))) {
            submitAnswers(token, code, submissionBody(operation, 0, invalid)).andExpect(status().isBadRequest());
        }
        assertSubmissionState(quiz, 0, 0, 0);

        String maxText = "🎯".repeat(2000);
        submitAnswers(token, code, submissionBody(operation, 0, List.of(
                choiceAnswer(single, a), choiceAnswer(multiple, c), textAnswer(text, maxText))))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT answer_text FROM quiz_answer_detail WHERE question_id = ?", String.class, text))
                .isEqualTo(maxText);
        assertSubmissionState(quiz, 1, 3, 1);
    }

    @Test
    void submitAnswersReplaysCanonicalRequestEvenAfterUnpublishAndRejectsOtherPayloads() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 4);
        long multiple = seedQuestion(quiz, 2, "多選", "MULTIPLE", true);
        long a = seedOption(multiple, 1, "甲");
        long b = seedOption(multiple, 2, "乙");
        long text = seedQuestion(quiz, 3, "文字", "TEXT", true);
        String code = shareCode(quiz);
        UUID operation = UUID.randomUUID();
        var answers = List.of(choiceAnswer(multiple, b, a), textAnswer(text, "原文"));
        String original = content(submitAnswers(token, code, submissionBody(operation, 4, answers))
                .andExpect(status().isCreated()).andReturn());

        submitAnswers(token, code, submissionBody(UUID.randomUUID(), 4, answers)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此帳號已填答過問卷"));
        submitAnswers(token, code, submissionBody(operation, 4, List.of(choiceAnswer(multiple, a, b), textAnswer(text, "改文"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));

        unpublish(issue(owner), quiz, UUID.randomUUID(), 4).andExpect(status().isOk());
        submitAnswers(issue(createAccount("MEMBER")), code, submissionBody(UUID.randomUUID(), 5, answers))
                .andExpect(status().isNotFound());
        String replay = content(submitAnswers(token, code, submissionBody(operation, 4,
                List.of(textAnswer(text, "原文"), choiceAnswer(multiple, a, b))))
                .andExpect(status().isCreated()).andReturn());
        assertThat(json.readTree(replay)).isEqualTo(json.readTree(original));
        assertSubmissionState(quiz, 1, 3, 1);
    }

    @Test
    void submitAnswersConcurrentIdenticalOperationReturnsOneReceipt() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 0);
        long text = seedQuestion(quiz, 2, "必填文字", "TEXT", true);
        String code = shareCode(quiz);
        String request = submissionBody(UUID.randomUUID(), 0, List.of(textAnswer(text, "答")));

        var results = race(() -> submitAnswers(token, code, request), () -> submitAnswers(token, code, request));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(201, 201);
        assertThat(json.readTree(content(results.getFirst()))).isEqualTo(json.readTree(content(results.getLast())));
        assertSubmissionState(quiz, 1, 1, 1);
    }

    @RepeatedTest(5)
    void submitAnswersConcurrentDifferentOperationsForOneAccountStoreOneSubmission() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 0);
        long text = seedQuestion(quiz, 2, "必填文字", "TEXT", true);
        String code = shareCode(quiz);
        String first = submissionBody(UUID.randomUUID(), 0, List.of(textAnswer(text, "甲")));
        String second = submissionBody(UUID.randomUUID(), 0, List.of(textAnswer(text, "乙")));

        var results = race(() -> submitAnswers(token, code, first), () -> submitAnswers(token, code, second));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(201, 409);
        assertSubmissionState(quiz, 1, 1, 1);
    }

    @Test
    void submitAnswersLeavesNoDetailsOrOperationWhenMainInsertFails() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 0);
        long text = seedQuestion(quiz, 2, "必填文字", "TEXT", true);
        String code = shareCode(quiz);
        String request = submissionBody(UUID.randomUUID(), 0, List.of(textAnswer(text, "有效答案")));

        doAnswer(call -> {
            QuizSubmission submission = call.getArgument(0);
            ReflectionTestUtils.setField(submission, "nameSnapshot", "X".repeat(101));
            return submissionDao.save(submission);
        }).when(submissionDao).saveAndFlush(any(QuizSubmission.class));

        assertThatThrownBy(() -> submitAnswers(token, code, request))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("name_snapshot");
        assertSubmissionState(quiz, 0, 0, 0);
    }

    @Test
    void submitAnswersRollsBackMainAndAlreadyInsertedDetailWhenLaterDetailInsertFails() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 0);
        long firstQuestion = seedQuestion(quiz, 2, "必填文字一", "TEXT", true);
        long secondQuestion = seedQuestion(quiz, 3, "必填文字二", "TEXT", true);
        String code = shareCode(quiz);
        String request = submissionBody(UUID.randomUUID(), 0,
                List.of(textAnswer(firstQuestion, "有效答案一"), textAnswer(secondQuestion, "有效答案二")));

        doAnswer(call -> {
            List<QuizAnswerDetail> pending = call.getArgument(0);
            answerDetailDao.saveAndFlush(pending.getFirst());
            long submissionId = jdbc.queryForObject(
                    "SELECT id FROM quiz_submission WHERE quiz_id = ? AND user_account = ?", Long.class, quiz, respondent);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_answer_detail WHERE submission_id = ?",
                    Integer.class, submissionId)).isEqualTo(1);
            return List.of(answerDetailDao.saveAndFlush(
                    QuizAnswerDetail.create(submissionId, Long.MAX_VALUE, null, "注入外鍵錯誤")));
        }).when(answerDetailDao).saveAll(anyList());

        assertThatThrownBy(() -> submitAnswers(token, code, request))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("fk_quiz_answer_detail_question");
        assertSubmissionState(quiz, 0, 0, 0);
    }

    private ResultActions submitAnswers(String token, String shareCode, String request) throws Exception {
        return mvc.perform(post(SUBMIT_PATH, shareCode).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    private String submissionBody(UUID operation, long version, List<Map<String, Object>> answers) {
        return json.writeValueAsString(Map.of("operationId", operation, "version", version, "answers", answers));
    }

    private static Map<String, Object> choiceAnswer(long questionId, Long... selectedOptions) {
        return Map.of("questionId", questionId, "selectedOptionIds", List.of(selectedOptions));
    }

    private static Map<String, Object> textAnswer(long questionId, String text) {
        return Map.of("questionId", questionId, "answerText", text);
    }

    private void assertSubmissionState(long quiz, int submissions, int details, int operations) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_submission WHERE quiz_id = ?", Integer.class, quiz))
                .isEqualTo(submissions);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_answer_detail d JOIN question q ON q.id = d.question_id WHERE q.quiz_id = ?
                """, Integer.class, quiz)).isEqualTo(details);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'SUBMIT'
                """, Integer.class, quiz)).isEqualTo(operations);
    }

    @Test
    void ownSubmissionRequiresValidAuthenticationAndHidesMissingRecords() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String outsider = createAccount("MEMBER");
        long quiz = createPublishedQuiz(owner, owner, 0);
        String code = shareCode(quiz);
        String token = issue(respondent);
        seedOwnSubmission(quiz, respondent);

        mvc.perform(get(OWN_SUBMISSION_PATH, code)).andExpect(status().isUnauthorized());
        readOwnSubmission("invalid", code).andExpect(status().isUnauthorized());
        String knownQuiz = content(readOwnSubmission(issue(outsider), code)
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist()).andReturn());
        String unknownQuiz = content(readOwnSubmission(issue(outsider), UUID.randomUUID().toString())
                .andExpect(status().isNotFound()).andReturn());
        assertThat(json.readTree(knownQuiz)).isEqualTo(json.readTree(unknownQuiz));

        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answers").isArray())
                .andExpect(jsonPath("$.data.answers.length()").value(0));
    }

    @Test
    void ownSubmissionScopesEveryRoleToTheAuthenticatedAccount() throws Exception {
        String owner = createAccount("ADMIN");
        long quiz = createPublishedQuiz(owner, owner, 3);
        long question = seedQuestion(quiz, 2, "文字", "TEXT", true);
        String code = shareCode(quiz);
        Map<String, Long> submissionIds = new HashMap<>();

        Map<String, String> roles = Map.of("MEMBER", createAccount("MEMBER"), "ADMIN", createAccount("ADMIN"),
                "SUPER_ADMIN", createAccount("SUPER_ADMIN"));
        for (var role : roles.entrySet()) {
            long submission = seedOwnSubmission(quiz, role.getValue());
            seedOwnAnswer(submission, question, null, role.getKey());
            submissionIds.put(role.getKey(), submission);
        }
        for (var role : roles.entrySet()) {
            String otherRole = "MEMBER".equals(role.getKey()) ? "ADMIN" : "MEMBER";
            mvc.perform(get(OWN_SUBMISSION_PATH, code)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(role.getValue()))
                    .queryParam("account", roles.get(otherRole))
                    .queryParam("submissionId", submissionIds.get(otherRole).toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.submissionId").value(submissionIds.get(role.getKey())))
                    .andExpect(jsonPath("$.data.answers.length()").value(1))
                    .andExpect(jsonPath("$.data.answers[0].answerText").value(role.getKey()));
        }
        readOwnSubmission(issue(owner), code).andExpect(status().isNotFound());
        readOwnSubmission(issue(createAccount("SUPER_ADMIN")), code).andExpect(status().isNotFound());
    }

    @Test
    void ownSubmissionReturnsCurrentAnswerDetailsFirstUtcTimeAndIndependentSubmissionVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 9);
        long single = seedQuestion(quiz, 2, "單選", "SINGLE", true);
        long chosen = seedOption(single, 1, "單選答案");
        long multiple = seedQuestion(quiz, 3, "多選", "MULTIPLE", true);
        long a = seedOption(multiple, 1, "甲");
        long b = seedOption(multiple, 2, "乙");
        long text = seedQuestion(quiz, 4, "文字", "TEXT", true);
        String code = shareCode(quiz);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, single, chosen, null);
        seedOwnAnswer(submission, multiple, a, null);
        seedOwnAnswer(submission, multiple, b, null);
        seedOwnAnswer(submission, text, null, "原文");
        String submittedAt = "2024-02-29T06:07:08Z";

        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(0))
                .andExpect(jsonPath("$.data.submittedAt").value(submittedAt));

        String newText = "  修改後的第一行\n第二行  ";
        jdbc.update("""
                UPDATE quiz_submission SET version = 4, updated_at = DATE_ADD(submit_time, INTERVAL 1 DAY) WHERE id = ?
                """, submission);
        jdbc.update("UPDATE quiz_answer_detail SET answer_text = ? WHERE submission_id = ? AND question_id = ?",
                newText, submission, text);

        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.submissionId").value(submission))
                .andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.submissionVersion").value(4))
                .andExpect(jsonPath("$.data.submittedAt").value(submittedAt))
                .andExpect(jsonPath("$.data.emailSnapshot").doesNotExist())
                .andExpect(jsonPath("$.data.answers.length()").value(4))
                .andExpect(jsonPath("$.data.answers[0].questionId").value(single))
                .andExpect(jsonPath("$.data.answers[0].selectedOptionId").value(chosen))
                .andExpect(jsonPath("$.data.answers[0].questionNo").value(2))
                .andExpect(jsonPath("$.data.answers[0].questionTitle").value("單選"))
                .andExpect(jsonPath("$.data.answers[0].selectedOptionText").value("單選答案"))
                .andExpect(jsonPath("$.data.answers[0].answerText").doesNotExist())
                .andExpect(jsonPath("$.data.answers[1].questionId").value(multiple))
                .andExpect(jsonPath("$.data.answers[1].selectedOptionId").value(a))
                .andExpect(jsonPath("$.data.answers[2].questionId").value(multiple))
                .andExpect(jsonPath("$.data.answers[2].selectedOptionId").value(b))
                .andExpect(jsonPath("$.data.answers[3].questionId").value(text))
                .andExpect(jsonPath("$.data.answers[3].selectedOptionId").doesNotExist())
                .andExpect(jsonPath("$.data.answers[3].answerText").value(newText));
    }

    @Test
    void ownSubmissionRemainsReadableAfterUnpublishExpiryAndTrash() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        String outsiderToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createPublishedQuiz(owner, owner, 4);
        long question = seedQuestion(quiz, 2, "歷史答案", "TEXT", true);
        String code = shareCode(quiz);
        seedOwnAnswer(seedOwnSubmission(quiz, respondent), question, null, "保留的回答");
        var original = json.readTree(content(readOwnSubmission(token, code).andExpect(status().isOk()).andReturn()));

        unpublish(issue(owner), quiz, UUID.randomUUID(), 4).andExpect(status().isOk());
        assertOwnHistoryUnchanged(token, outsiderToken, code, original);

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(quiz, today.minusDays(3), today.minusDays(1));
        jdbc.update("UPDATE quiz SET is_published = 1 WHERE id = ?", quiz);
        assertOwnHistoryUnchanged(token, outsiderToken, code, original);

        setQuizDates(quiz, today, today.plusDays(1));
        jdbc.update("UPDATE quiz SET is_published = 0, deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?",
                owner, quiz);
        assertOwnHistoryUnchanged(token, outsiderToken, code, original);
    }

    @Test
    void ownSubmissionCanBeReadAfterSubmittingThroughTheApi() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 0);
        long question = seedQuestion(quiz, 2, "文字題", "TEXT", true);
        String code = shareCode(quiz);
        UUID operationId = UUID.randomUUID();
        Instant now = Instant.ofEpochSecond(Instant.now().getEpochSecond(), 321_000_000);
        String receipt;
        try (var time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            time.when(Instant::now).thenReturn(now);
            receipt = content(submitAnswers(token, code, submissionBody(operationId, 0,
                    List.of(textAnswer(question, "填答後查看")))).andExpect(status().isCreated()).andReturn());
        }
        long submissionId = JsonPath.<Number>read(receipt, "$.data.submissionId").longValue();
        LocalDateTime submittedAt = LocalDateTime.ofInstant(Instant.ofEpochSecond(now.getEpochSecond()), ZoneOffset.UTC);
        assertThat(jdbc.queryForObject("SELECT submit_time FROM quiz_submission WHERE id = ?",
                LocalDateTime.class, submissionId)).isEqualTo(submittedAt);
        assertThat(jdbc.queryForObject("SELECT updated_at FROM quiz_submission WHERE id = ?",
                LocalDateTime.class, submissionId)).isEqualTo(submittedAt);
        assertThat(jdbc.queryForObject("SELECT completed_at FROM quiz_operation WHERE operation_id = ?",
                LocalDateTime.class, operationId.toString())).isEqualTo(LocalDateTime.ofInstant(now, ZoneOffset.UTC));

        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(JsonPath.<Number>read(receipt, "$.data.submissionId").longValue()))
                .andExpect(jsonPath("$.data.submittedAt").value(JsonPath.<String>read(receipt, "$.data.submittedAt")))
                .andExpect(jsonPath("$.data.submissionVersion").value(0))
                .andExpect(jsonPath("$.data.answers[0].answerText").value("填答後查看"));
    }

    @Test
    void ownSubmissionDirectoryScopesEveryRoleToItsOwnRecordsAcrossQuizzes() throws Exception {
        String owner = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String admin = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        long first = createPublishedQuiz(owner, owner, 0);
        long second = createPublishedQuiz(owner, superAdmin, 0);
        long third = createPublishedQuiz(owner, owner, 0);
        long memberFirst = seedOwnSubmission(first, member);
        long memberSecond = seedOwnSubmission(second, member);
        long adminFirst = seedOwnSubmission(first, admin);
        long adminThird = seedOwnSubmission(third, admin);
        long superFirst = seedOwnSubmission(first, superAdmin);
        long superThird = seedOwnSubmission(third, superAdmin);

        var expected = Map.of(member, List.of(memberSecond, memberFirst), admin, List.of(adminThird, adminFirst),
                superAdmin, List.of(superThird, superFirst));
        for (var entry : expected.entrySet()) {
            String account = entry.getKey();
            String otherAccount = account.equals(member) ? admin : member;
            var response = mvc.perform(get("/api/me/submissions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(account))
                    .queryParam("account", otherAccount)
                    .queryParam("userAccount", otherAccount)
                    .queryParam("submissionId", expected.get(otherAccount).getFirst().toString()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalItems").value(2))
                    .andExpect(jsonPath("$.data.totalPages").value(1)).andReturn();
            assertThat(ownSubmissionDirectoryIds(content(response))).containsExactlyElementsOf(entry.getValue());
        }

        ownSubmissionDirectory(issue(owner), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(0));
    }

    @Test
    void ownSubmissionDirectoryPaginatesAndOrdersByFirstSubmissionThenDescendingId() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String other = createAccount("MEMBER");
        String token = issue(respondent);
        var newer = new ArrayList<Long>();
        var older = new ArrayList<Long>();
        for (int i = 0; i < 23; i++) {
            long quiz = createPublishedQuiz(owner, owner, 0);
            long submission = seedOwnSubmission(quiz, respondent);
            if (i % 2 == 0) {
                jdbc.update("UPDATE quiz_submission SET submit_time = '2026-01-01 00:00:00' WHERE id = ?", submission);
                newer.add(submission);
            } else {
                jdbc.update("UPDATE quiz_submission SET updated_at = '2026-02-01 00:00:00' WHERE id = ?", submission);
                older.add(submission);
            }
            if (i < 3) {
                seedOwnSubmission(quiz, other);
            }
        }
        var expected = new ArrayList<>(newer.reversed());
        expected.addAll(older.reversed());

        assertOwnSubmissionDirectoryPage(token, null, 1, expected.subList(0, 10));
        assertOwnSubmissionDirectoryPage(token, "2", 2, expected.subList(10, 20));
        assertOwnSubmissionDirectoryPage(token, "3", 3, expected.subList(20, 23));
        assertOwnSubmissionDirectoryPage(token, "4", 4, List.of());
        assertOwnSubmissionDirectoryPage(token, "2147483647", Integer.MAX_VALUE, List.of());
    }

    @Test
    void ownSubmissionDirectoryKeepsRecordsAfterUnpublishExpiryAndTrash() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long unpublishedQuiz = createPublishedQuiz(owner, owner, 4);
        long expiredQuiz = createPublishedQuiz(owner, owner, 4);
        long trashedQuiz = createPublishedQuiz(owner, owner, 4);
        long unpublished = seedOwnSubmission(unpublishedQuiz, respondent);
        long expired = seedOwnSubmission(expiredQuiz, respondent);
        long trashed = seedOwnSubmission(trashedQuiz, respondent);

        var baseline = json.readTree(content(ownSubmissionDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(3)).andReturn()));
        unpublish(ownerToken, unpublishedQuiz, UUID.randomUUID(), 4).andExpect(status().isOk());
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(expiredQuiz, today.minusDays(3), today.minusDays(1));
        trashQuiz(ownerToken, trashedQuiz, UUID.randomUUID(), 4).andExpect(status().isOk());

        String response = content(ownSubmissionDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(3)).andReturn());
        assertThat(ownSubmissionDirectoryIds(response)).containsExactly(trashed, expired, unpublished);
        assertThat(json.readTree(response)).isEqualTo(baseline);
        for (var item : baseline.get("data").get("items")) {
            readOwnSubmission(token, item.get("shareCode").asText()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.submissionId").value(item.get("submissionId").asLong()));
        }
    }

    @Test
    void ownSubmissionDirectoryFieldsAndShareCodeMatchTheOwnDetail() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 12);
        jdbc.update("UPDATE quiz SET title = '清單問卷標題' WHERE id = ?", quiz);
        long question = seedQuestion(quiz, 2, "文字題", "TEXT", true);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, question, null, "本人答案");
        jdbc.update("""
                UPDATE quiz_submission SET updated_at = '2024-03-02 09:17:28.321', version = 7 WHERE id = ?
                """, submission);

        String response = content(ownSubmissionDirectory(token, "1").andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].submissionId").value(submission))
                .andExpect(jsonPath("$.data.items[0].quizId").value(quiz))
                .andExpect(jsonPath("$.data.items[0].quizTitle").value("清單問卷標題"))
                .andExpect(jsonPath("$.data.items[0].shareCode").value(shareCode(quiz)))
                .andExpect(jsonPath("$.data.items[0].submittedAt").value("2024-02-29T06:07:08Z"))
                .andExpect(jsonPath("$.data.items[0].updatedAt").value("2024-03-02T09:17:28.321Z"))
                .andExpect(jsonPath("$.data.items[0].submissionVersion").value(7)).andReturn());

        Map<String, Object> summary = JsonPath.read(response, "$.data.items[0]");
        assertThat(summary.keySet()).containsExactlyInAnyOrder("submissionId", "quizId", "quizTitle", "shareCode",
                "submittedAt", "updatedAt", "submissionVersion");
        String code = (String) summary.get("shareCode");
        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(submission))
                .andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.submittedAt").value(summary.get("submittedAt")))
                .andExpect(jsonPath("$.data.submissionVersion").value(7))
                .andExpect(jsonPath("$.data.answers[0].questionId").value(question))
                .andExpect(jsonPath("$.data.answers[0].answerText").value("本人答案"));
        readOwnSubmission(issue(createAccount("SUPER_ADMIN")), code).andExpect(status().isNotFound());
    }

    @Test
    void ownSubmissionDirectoryRequiresLoginAndHandlesEmptyAndInvalidPages() throws Exception {
        mvc.perform(get("/api/me/submissions")).andExpect(status().isUnauthorized());
        ownSubmissionDirectory("invalid.jwt", null).andExpect(status().isUnauthorized());

        String token = issue(createAccount("MEMBER"));
        for (String invalid : List.of("0", "-1", "abc", "1.5", "2147483648")) {
            ownSubmissionDirectory(token, invalid).andExpect(status().isBadRequest())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.message").value("頁碼須為大於或等於 1 的整數"));
        }
        ownSubmissionDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    private void assertOwnSubmissionDirectoryPage(String token, String requestedPage, int page, List<Long> expected)
            throws Exception {
        String response = content(ownSubmissionDirectory(token, requestedPage).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(23))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(expected.size())).andReturn());
        assertThat(ownSubmissionDirectoryIds(response)).containsExactlyElementsOf(expected);
    }

    private List<Long> ownSubmissionDirectoryIds(String response) {
        var ids = new ArrayList<Long>();
        for (var item : json.readTree(response).get("data").get("items")) {
            ids.add(item.get("submissionId").asLong());
        }
        return ids;
    }

    private ResultActions ownSubmissionDirectory(String token, String page) throws Exception {
        var request = get("/api/me/submissions").header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (page != null) {
            request.queryParam("page", page);
        }
        return mvc.perform(request);
    }

    private long seedOwnSubmission(long quiz, String account) {
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, '2024-02-29 06:07:08', '歷史作答', '0900000000', ?, 24, '2024-02-29 06:07:08')
                """, quiz, account, account + "@example.invalid");
        return jdbc.queryForObject("SELECT id FROM quiz_submission WHERE quiz_id = ? AND user_account = ?",
                Long.class, quiz, account);
    }

    private void seedOwnAnswer(long submission, long question, Long option, String text) {
        jdbc.update("""
                INSERT INTO quiz_answer_detail (submission_id, question_id, selected_option_id, answer_text)
                VALUES (?, ?, ?, ?)
                """, submission, question, option, text);
    }

    private void assertOwnHistoryUnchanged(String token, String outsiderToken, String code,
            tools.jackson.databind.JsonNode original) throws Exception {
        readAnswerForm(token, code).andExpect(status().isNotFound());
        String current = content(readOwnSubmission(token, code).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(current)).isEqualTo(original);
        readOwnSubmission(outsiderToken, code).andExpect(status().isNotFound());
    }

    private ResultActions readOwnSubmission(String token, String code) throws Exception {
        return mvc.perform(get(OWN_SUBMISSION_PATH, code).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void editOwnSubmissionRequiresAnEligibleRespondentAndNeverUpdatesAnotherAccount() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        String suspended = createAccount("MEMBER");
        String unverified = createAccount("MEMBER");
        long quiz = createPublishedQuiz(creator, owner, 4);
        String code = shareCode(quiz);
        long question = seedQuestion(quiz, 2, "文字", "TEXT", true);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, question, null, "一般會員原答案");
        long adminSubmission = seedOwnSubmission(quiz, superAdmin);
        seedOwnAnswer(adminSubmission, question, null, "超級管理員原答案");
        seedOwnSubmission(quiz, creator);
        seedOwnSubmission(quiz, owner);
        seedOwnSubmission(quiz, suspended);
        seedOwnSubmission(quiz, unverified);
        String suspendedToken = issue(suspended);
        String unverifiedToken = issue(unverified);
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", suspended);
        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", unverified);
        String request = editOwnBody(UUID.randomUUID(), 4, 0, List.of(textAnswer(question, "新答案")));

        mvc.perform(put(OWN_SUBMISSION_PATH, code).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());
        editOwnSubmission(suspendedToken, code, request).andExpect(status().isUnauthorized());
        editOwnSubmission(unverifiedToken, code, request).andExpect(status().isUnauthorized());
        editOwnSubmission(issue(creator), code, request).andExpect(status().isForbidden());
        editOwnSubmission(issue(owner), code, request).andExpect(status().isForbidden());
        editOwnSubmission(issue(createAccount("MEMBER")), code, request).andExpect(status().isNotFound());
        editOwnSubmission(issue(createAccount("SUPER_ADMIN")), code, request).andExpect(status().isNotFound());

        mvc.perform(put(OWN_SUBMISSION_PATH, code)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(superAdmin))
                .queryParam("account", respondent).queryParam("submissionId", Long.toString(submission))
                .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(adminSubmission));
        readOwnSubmission(issue(respondent), code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(0))
                .andExpect(jsonPath("$.data.answers[0].answerText").value("一般會員原答案"));
        readOwnSubmission(issue(superAdmin), code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(1))
                .andExpect(jsonPath("$.data.answers[0].answerText").value("新答案"));
        assertThat(editOperationCount(quiz)).isEqualTo(1);
    }

    @Test
    void editOwnSubmissionRequiresAnOpenQuizAndIncludesTaipeiStartAndEndDates() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 2);
        long submission = seedOwnSubmission(quiz, respondent);
        String code = shareCode(quiz);
        String request = editOwnBody(UUID.randomUUID(), 2, 0, List.of());
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(quiz, today.plusDays(1), today.plusDays(2));
        editOwnSubmission(token, code, request).andExpect(status().isNotFound());
        setQuizDates(quiz, today.minusDays(2), today.minusDays(1));
        editOwnSubmission(token, code, request).andExpect(status().isNotFound());
        setQuizDates(quiz, today, today);
        jdbc.update("UPDATE quiz SET is_published = 0 WHERE id = ?", quiz);
        editOwnSubmission(token, code, request).andExpect(status().isNotFound());
        jdbc.update("UPDATE quiz SET is_published = 1, deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?",
                owner, quiz);
        editOwnSubmission(token, code, request).andExpect(status().isNotFound());
        assertThat(editOperationCount(quiz)).isZero();
        assertThat(jdbc.queryForObject("SELECT version FROM quiz_submission WHERE id = ?", Long.class, submission)).isZero();

        jdbc.update("UPDATE quiz SET deleted_at = NULL, deleted_by = NULL WHERE id = ?", quiz);
        editOwnSubmission(token, code, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(1));
    }

    @Test
    void editOwnSubmissionKeepsFirstTimestampAndSnapshotsAndReconcilesAllAnswerTypes() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 6);
        long single = seedQuestion(quiz, 2, "單選", "SINGLE", true);
        long oldSingle = seedOption(single, 1, "原選項");
        long newSingle = seedOption(single, 2, "新選項");
        long multi = seedQuestion(quiz, 3, "多選", "MULTIPLE", true);
        long kept = seedOption(multi, 1, "保留");
        long removed = seedOption(multi, 2, "移除");
        long added = seedOption(multi, 3, "新增");
        long text = seedQuestion(quiz, 4, "文字", "TEXT", true);
        long optional = seedQuestion(quiz, 5, "選填文字", "TEXT", false);
        String code = shareCode(quiz);
        String original = content(submitAnswers(token, code, submissionBody(UUID.randomUUID(), 6, List.of(
                choiceAnswer(single, oldSingle), choiceAnswer(multi, kept, removed),
                textAnswer(text, "原文字"), textAnswer(optional, "原選填"))))
                .andExpect(status().isCreated()).andReturn());
        long submission = JsonPath.<Number>read(original, "$.data.submissionId").longValue();
        String snapshotSql = """
                SELECT id, user_account, submit_time, name_snapshot, phone_snapshot, email_snapshot, age_snapshot
                FROM quiz_submission WHERE id = ?
                """;
        var originalSnapshot = jdbc.queryForMap(snapshotSql, submission);
        long retainedId = jdbc.queryForObject("SELECT id FROM quiz_answer_detail WHERE submission_id = ? AND selected_option_id = ?",
                Long.class, submission, kept);
        long textId = jdbc.queryForObject("SELECT id FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?",
                Long.class, submission, text);
        jdbc.update("UPDATE quiz_user SET name = '新名字', phone = '0911111111', email = ?, birth_date = '2002-02-02' WHERE account = ?",
                respondent + ".changed@example.invalid", respondent);
        String newText = "  新文字\n保留空白  ";
        UUID operation = UUID.randomUUID();

        String edited = content(editOwnSubmission(token, code, editOwnBody(operation, 6, 0, List.of(
                choiceAnswer(single, newSingle), choiceAnswer(multi, added, kept),
                textAnswer(text, newText), textAnswer(optional, " \n "))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.submissionId").value(submission))
                .andExpect(jsonPath("$.data.submissionVersion").value(1))
                .andExpect(jsonPath("$.data.submittedAt").value(JsonPath.<String>read(original, "$.data.submittedAt")))
                .andReturn());

        assertThat(jdbc.queryForMap(snapshotSql, submission)).isEqualTo(originalSnapshot);
        assertThat(jdbc.queryForList("SELECT selected_option_id FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?",
                Long.class, submission, single)).containsExactly(newSingle);
        assertThat(jdbc.queryForList("SELECT selected_option_id FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?",
                Long.class, submission, multi)).containsExactlyInAnyOrder(kept, added);
        assertThat(jdbc.queryForObject("SELECT id FROM quiz_answer_detail WHERE submission_id = ? AND selected_option_id = ?",
                Long.class, submission, kept)).isEqualTo(retainedId);
        assertThat(jdbc.queryForObject("SELECT answer_text FROM quiz_answer_detail WHERE id = ?", String.class, textId))
                .isEqualTo(newText);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_answer_detail WHERE submission_id = ? AND question_id = ?",
                Integer.class, submission, optional)).isZero();
        assertThat(jdbc.queryForObject("SELECT version FROM quiz WHERE id = ?", Long.class, quiz)).isEqualTo(6L);
        var storedTimes = jdbc.queryForObject("""
                SELECT DATE_FORMAT(s.updated_at, '%Y-%m-%dT%H:%i:%s.%f'),
                       DATE_FORMAT(o.completed_at, '%Y-%m-%dT%H:%i:%s.%f')
                FROM quiz_submission s JOIN quiz_operation o ON o.quiz_id = s.quiz_id AND o.user_account = s.user_account
                WHERE s.id = ? AND o.operation_id = ?
                """, (row, index) -> List.of(LocalDateTime.parse(row.getString(1)), LocalDateTime.parse(row.getString(2))),
                submission, operation.toString());
        var expectedTime = LocalDateTime.ofInstant(Instant.parse(JsonPath.read(edited, "$.data.updatedAt")), ZoneOffset.UTC);
        assertThat(storedTimes).containsExactly(expectedTime, expectedTime);
        assertThat(editOperationCount(quiz)).isEqualTo(1);
    }

    @Test
    void editOwnSubmissionRejectsInvalidAnswersAndOldVersionsBeforeWriting() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 3);
        long question = seedQuestion(quiz, 2, "單選必填", "SINGLE", true);
        long a = seedOption(question, 1, "甲");
        long b = seedOption(question, 2, "乙");
        long multi = seedQuestion(quiz, 3, "多選必填", "MULTIPLE", true);
        long c = seedOption(multi, 1, "丙");
        long text = seedQuestion(quiz, 4, "文字必填", "TEXT", true);
        long foreign = seedQuestion(createPublishedQuiz(owner, owner, 0), 2, "別份問卷", "TEXT", false);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, question, a, null);
        seedOwnAnswer(submission, multi, c, null);
        seedOwnAnswer(submission, text, null, "原文");
        jdbc.update("UPDATE quiz_submission SET version = 2 WHERE id = ?", submission);
        String code = shareCode(quiz);
        var valid = List.of(choiceAnswer(question, b), choiceAnswer(multi, c), textAnswer(text, "新文字"));
        UUID operation = UUID.randomUUID();

        editOwnSubmission(token, code, editOwnBody(operation, 2, 2, valid)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        editOwnSubmission(token, code, editOwnBody(operation, 3, 1, valid)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("回覆版本已變更，請重新載入"));
        for (var invalid : List.of(
                List.of(choiceAnswer(question, a), choiceAnswer(multi, c)),
                List.of(choiceAnswer(question, a, b), choiceAnswer(multi, c), textAnswer(text, "有效文字")),
                List.of(choiceAnswer(question, c), choiceAnswer(multi, c), textAnswer(text, "有效文字")),
                List.of(choiceAnswer(question, b), choiceAnswer(multi, c, c), textAnswer(text, "有效文字")),
                List.of(choiceAnswer(question, b), choiceAnswer(multi, c), choiceAnswer(text, c)),
                List.of(choiceAnswer(question, b), choiceAnswer(multi, c), textAnswer(text, " \n ")),
                List.of(choiceAnswer(question, b), choiceAnswer(multi, c), textAnswer(text, "🎯".repeat(2001))),
                List.of(choiceAnswer(question, b), choiceAnswer(multi, c), textAnswer(text, "有效文字"),
                        textAnswer(foreign, "別份問卷答案")))) {
            editOwnSubmission(token, code, editOwnBody(operation, 3, 2, invalid)).andExpect(status().isBadRequest());
        }
        assertThat(editOperationCount(quiz)).isZero();
        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(2))
                .andExpect(jsonPath("$.data.answers[0].selectedOptionId").value(a))
                .andExpect(jsonPath("$.data.answers[2].answerText").value("原文"));
        editOwnSubmission(token, code, editOwnBody(operation, 3, 2, valid)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(3));
        assertThat(editOperationCount(quiz)).isEqualTo(1);
    }

    @Test
    void editOwnSubmissionConcurrentReplaysReturnSameReceiptAndOnlyOneUpdate() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 5);
        long text = seedQuestion(quiz, 2, "文字", "TEXT", true);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, text, null, "原文");
        String code = shareCode(quiz);
        UUID operation = UUID.randomUUID();
        String request = editOwnBody(operation, 5, 0, List.of(textAnswer(text, "新文字")));

        var results = race(() -> editOwnSubmission(token, code, request), () -> editOwnSubmission(token, code, request));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        var first = json.readTree(content(results.getFirst()));
        assertThat(json.readTree(content(results.getLast()))).isEqualTo(first);
        editOwnSubmission(token, code, editOwnBody(operation, 5, 0, List.of(textAnswer(text, "不同文字"))))
                .andExpect(status().isConflict());
        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(1))
                .andExpect(jsonPath("$.data.answers[0].answerText").value("新文字"));

        unpublish(issue(owner), quiz, UUID.randomUUID(), 5).andExpect(status().isOk());
        String replay = content(editOwnSubmission(token, code, request).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(replay)).isEqualTo(first);
        assertThat(editOperationCount(quiz)).isEqualTo(1);
    }

    @Test
    void editOwnSubmissionConcurrentDifferentOperationsRejectTheSecondVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 0);
        long text = seedQuestion(quiz, 2, "文字", "TEXT", true);
        seedOwnAnswer(seedOwnSubmission(quiz, respondent), text, null, "原文");
        String code = shareCode(quiz);
        String first = editOwnBody(UUID.randomUUID(), 0, 0, List.of(textAnswer(text, "甲")));
        String second = editOwnBody(UUID.randomUUID(), 0, 0, List.of(textAnswer(text, "乙")));

        var results = race(() -> editOwnSubmission(token, code, first), () -> editOwnSubmission(token, code, second));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        String winningAnswer = results.getFirst().getResponse().getStatus() == 200 ? "甲" : "乙";
        readOwnSubmission(token, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionVersion").value(1))
                .andExpect(jsonPath("$.data.answers[0].answerText").value(winningAnswer));
        assertThat(editOperationCount(quiz)).isEqualTo(1);
    }

    @Test
    void editOwnSubmissionRollsBackVersionAndDetailsWhenMysqlRejectsAnAnswerWrite() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 0);
        long text = seedQuestion(quiz, 2, "原有文字", "TEXT", true);
        long optional = seedQuestion(quiz, 3, "原有選填", "TEXT", false);
        long additional = seedQuestion(quiz, 4, "加填文字", "TEXT", false);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, text, null, "原文");
        seedOwnAnswer(submission, optional, null, "原選填");
        String code = shareCode(quiz);
        String mainSql = "SELECT * FROM quiz_submission WHERE id = ?";
        String detailSql = "SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id";
        var mainBefore = jdbc.queryForMap(mainSql, submission);
        var detailsBefore = jdbc.queryForList(detailSql, submission);
        String request = editOwnBody(UUID.randomUUID(), 0, 0,
                List.of(textAnswer(text, "新文字"), textAnswer(additional, "新選填")));

        doAnswer(call -> {
            List<QuizAnswerDetail> pending = call.getArgument(0);
            answerDetailDao.saveAndFlush(pending.getFirst());
            assertThat(jdbc.queryForObject("SELECT version FROM quiz_submission WHERE id = ?", Long.class, submission))
                    .isEqualTo(1L);
            assertThat(jdbc.queryForList("""
                    SELECT answer_text FROM quiz_answer_detail WHERE submission_id = ? ORDER BY question_id
                    """, String.class, submission)).containsExactly("新文字", "新選填");
            return List.of(answerDetailDao.saveAndFlush(
                    QuizAnswerDetail.create(submission, Long.MAX_VALUE, null, "注入外鍵錯誤")));
        }).when(answerDetailDao).saveAll(anyList());

        assertThatThrownBy(() -> editOwnSubmission(token, code, request))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("fk_quiz_answer_detail_question");
        assertThat(jdbc.queryForMap(mainSql, submission)).isEqualTo(mainBefore);
        assertThat(jdbc.queryForList(detailSql, submission)).isEqualTo(detailsBefore);
        assertThat(editOperationCount(quiz)).isZero();
    }

    private ResultActions editOwnSubmission(String token, String code, String request) throws Exception {
        return mvc.perform(put(OWN_SUBMISSION_PATH, code).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    private String editOwnBody(UUID operation, long version, long submissionVersion, List<Map<String, Object>> answers) {
        return json.writeValueAsString(Map.of("operationId", operation, "version", version,
                "submissionVersion", submissionVersion, "answers", answers));
    }

    private int editOperationCount(long quiz) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'EDIT_SUBMISSION'
                """, Integer.class, quiz);
    }

    @Test
    void statisticsOnlyAllowsTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        String formerOwnerToken = issue(owner);
        long quiz = createPublishedQuiz(creator, owner, 0);
        seedOwnSubmission(quiz, member);

        mvc.perform(get(STATISTICS_PATH, quiz)).andExpect(status().isUnauthorized());
        statistics(formerOwnerToken, quiz).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.totalRespondents").value(1));
        statistics(issue(superAdmin), quiz).andExpect(status().isOk());
        for (String denied : List.of(creator, outsider, member)) {
            statistics(issue(denied), quiz).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        statistics(issue(superAdmin), Long.MAX_VALUE).andExpect(status().isNotFound());

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, quiz);
        statistics(formerOwnerToken, quiz).andExpect(status().isForbidden());
        statistics(issue(outsider), quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quizId").value(quiz));
    }

    @Test
    void statisticsDistinguishesRespondentsFromSelectionsAndIncludesZeroVoteOptions() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String voterOne = createAccount("MEMBER");
        String voterTwo = createAccount("MEMBER");
        String voterThree = createAccount("MEMBER");
        String voterFour = createAccount("MEMBER");
        long quiz = createQuiz(owner, owner, 0);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(quiz, today, today.plusDays(1));
        long text = seedQuestion(quiz, 9, "文字題", "TEXT", false);
        long multiple = seedQuestion(quiz, 5, "多選題", "MULTIPLE", false);
        long single = seedQuestion(quiz, 2, "單選題", "SINGLE", false);
        long singleZero = seedOption(single, 7, "單選零票");
        long singleSecond = seedOption(single, 3, "單選乙");
        long singleFirst = seedOption(single, 1, "單選甲");
        long multiSecond = seedOption(multiple, 2, "多選乙");
        long multiFirst = seedOption(multiple, 1, "多選甲");
        long multiZero = seedOption(multiple, 5, "多選零票");
        publish(ownerToken, quiz, UUID.randomUUID(), 0).andExpect(status().isOk());

        String code = shareCode(quiz);
        submitAnswers(issue(voterOne), code, submissionBody(UUID.randomUUID(), 1, List.of(
                choiceAnswer(single, singleFirst), choiceAnswer(multiple, multiFirst, multiSecond),
                textAnswer(text, "不提供的個別文字答案")))).andExpect(status().isCreated());
        submitAnswers(issue(voterTwo), code, submissionBody(UUID.randomUUID(), 1, List.of(
                choiceAnswer(single, singleFirst), choiceAnswer(multiple, multiFirst)))).andExpect(status().isCreated());
        submitAnswers(issue(voterThree), code, submissionBody(UUID.randomUUID(), 1, List.of(
                choiceAnswer(single, singleSecond)))).andExpect(status().isCreated());
        submitAnswers(issue(voterFour), code, submissionBody(UUID.randomUUID(), 1, List.of()))
                .andExpect(status().isCreated());
        seedOwnSubmission(createPublishedQuiz(owner, owner, 0), voterFour);

        String response = content(statistics(ownerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.totalRespondents").value(4))
                .andExpect(jsonPath("$.data.questions.length()").value(3))
                .andExpect(jsonPath("$.data.questions[0].id").value(single))
                .andExpect(jsonPath("$.data.questions[0].questionNo").value(2))
                .andExpect(jsonPath("$.data.questions[0].type").value("SINGLE"))
                .andExpect(jsonPath("$.data.questions[0].answerCount").value(3))
                .andExpect(jsonPath("$.data.questions[0].totalSelections").value(3))
                .andExpect(jsonPath("$.data.questions[0].denominator").value(3))
                .andExpect(jsonPath("$.data.questions[0].options[0].id").value(singleFirst))
                .andExpect(jsonPath("$.data.questions[0].options[0].voteCount").value(2))
                .andExpect(jsonPath("$.data.questions[0].options[0].percentage").value(66.67))
                .andExpect(jsonPath("$.data.questions[0].options[1].id").value(singleSecond))
                .andExpect(jsonPath("$.data.questions[0].options[1].voteCount").value(1))
                .andExpect(jsonPath("$.data.questions[0].options[1].percentage").value(33.33))
                .andExpect(jsonPath("$.data.questions[0].options[2].id").value(singleZero))
                .andExpect(jsonPath("$.data.questions[0].options[2].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[0].options[2].percentage").value(0.0))
                .andExpect(jsonPath("$.data.questions[1].id").value(multiple))
                .andExpect(jsonPath("$.data.questions[1].questionNo").value(5))
                .andExpect(jsonPath("$.data.questions[1].type").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.questions[1].answerCount").value(2))
                .andExpect(jsonPath("$.data.questions[1].totalSelections").value(3))
                .andExpect(jsonPath("$.data.questions[1].denominator").value(3))
                .andExpect(jsonPath("$.data.questions[1].options[0].id").value(multiFirst))
                .andExpect(jsonPath("$.data.questions[1].options[0].voteCount").value(2))
                .andExpect(jsonPath("$.data.questions[1].options[0].percentage").value(66.67))
                .andExpect(jsonPath("$.data.questions[1].options[1].id").value(multiSecond))
                .andExpect(jsonPath("$.data.questions[1].options[1].voteCount").value(1))
                .andExpect(jsonPath("$.data.questions[1].options[1].percentage").value(33.33))
                .andExpect(jsonPath("$.data.questions[1].options[2].id").value(multiZero))
                .andExpect(jsonPath("$.data.questions[1].options[2].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[1].options[2].percentage").value(0.0))
                .andExpect(jsonPath("$.data.questions[2].id").value(text))
                .andExpect(jsonPath("$.data.questions[2].answerCount").value(1))
                .andExpect(jsonPath("$.data.questions[2].options.length()").value(0))
                .andReturn());
        assertThat(response).doesNotContain("不提供的個別文字答案", voterOne, "emailSnapshot", "userAccount");
    }

    @Test
    void statisticsPreservesZeroVoteOptionsWhenEveryDenominatorIsZero() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        long quiz = createPublishedQuiz(owner, owner, 0);
        long single = seedQuestion(quiz, 2, "無人作答的單選題", "SINGLE", false);
        long multiple = seedQuestion(quiz, 3, "無人作答的多選題", "MULTIPLE", false);
        for (long question : List.of(single, multiple)) {
            seedOption(question, 1, "甲");
            seedOption(question, 2, "乙");
        }

        statistics(ownerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalRespondents").value(0))
                .andExpect(jsonPath("$.data.questions[1].denominator").value(0))
                .andExpect(jsonPath("$.data.questions[1].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[1].options[0].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[1].options[1].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[1].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[1].options[0].percentage").value(0.0))
                .andExpect(jsonPath("$.data.questions[1].options[1].percentage").value(0.0))
                .andExpect(jsonPath("$.data.questions[2].denominator").value(0))
                .andExpect(jsonPath("$.data.questions[2].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[2].options[0].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[2].options[1].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[2].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[2].options[0].percentage").value(0.0))
                .andExpect(jsonPath("$.data.questions[2].options[1].percentage").value(0.0));
    }

    @Test
    void statisticsReflectsRevisedAnswersAndRetainsHistoryWhenQuizStopsAcceptingAnswers() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String memberToken = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(owner, owner, 1);
        long multiple = seedQuestion(quiz, 2, "多選題", "MULTIPLE", false);
        long a = seedOption(multiple, 1, "甲");
        long b = seedOption(multiple, 2, "乙");
        String code = shareCode(quiz);
        submitAnswers(memberToken, code, submissionBody(UUID.randomUUID(), 1, List.of(choiceAnswer(multiple, a, b))))
                .andExpect(status().isCreated());

        statistics(ownerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalRespondents").value(1))
                .andExpect(jsonPath("$.data.questions[1].denominator").value(2))
                .andExpect(jsonPath("$.data.questions[1].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[1].options[0].percentage").value(50.0))
                .andExpect(jsonPath("$.data.questions[1].options[1].percentage").value(50.0));
        editOwnSubmission(memberToken, code, editOwnBody(UUID.randomUUID(), 1, 0, List.of(choiceAnswer(multiple, b))))
                .andExpect(status().isOk());
        String afterEdit = content(statistics(ownerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalRespondents").value(1))
                .andExpect(jsonPath("$.data.questions[1].denominator").value(1))
                .andExpect(jsonPath("$.data.questions[1].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[1].options[0].voteCount").value(0))
                .andExpect(jsonPath("$.data.questions[1].options[1].voteCount").value(1))
                .andExpect(jsonPath("$.data.questions[1].options.length()").value(2))
                .andExpect(jsonPath("$.data.questions[1].options[0].percentage").value(0.0))
                .andExpect(jsonPath("$.data.questions[1].options[1].percentage").value(100.0))
                .andReturn());

        unpublish(ownerToken, quiz, UUID.randomUUID(), 1).andExpect(status().isOk());
        assertThat(json.readTree(content(statistics(ownerToken, quiz).andExpect(status().isOk()).andReturn())))
                .isEqualTo(json.readTree(afterEdit));
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, quiz);
        assertThat(json.readTree(content(statistics(ownerToken, quiz).andExpect(status().isOk()).andReturn())))
                .isEqualTo(json.readTree(afterEdit));
    }

    private ResultActions statistics(String token, long quiz) throws Exception {
        return mvc.perform(get(STATISTICS_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void submissionDirectoryOnlyAllowsTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        String managerToken = issue(manager);
        long quiz = createPublishedQuiz(creator, manager, 0);
        long submission = seedOwnSubmission(quiz, member);

        mvc.perform(get(SUBMISSION_DIRECTORY_PATH, quiz)).andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            submissionDirectory(issue(denied), quiz, null).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        for (String allowed : List.of(managerToken, issue(superAdmin))) {
            submissionDirectory(allowed, quiz, null).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.data.items[0].submissionId").value(submission));
        }
        submissionDirectory(issue(superAdmin), Long.MAX_VALUE, null).andExpect(status().isNotFound());

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, quiz);
        submissionDirectory(managerToken, quiz, null).andExpect(status().isForbidden());
        submissionDirectory(issue(outsider), quiz, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].submissionId").value(submission));
    }

    @Test
    void submissionDirectoryLimitsRowsToTheQuizAndPaginatesInStableTimeAndIdOrder() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishedQuiz(manager, manager, 0);
        long otherQuiz = createPublishedQuiz(manager, manager, 0);
        var newerIds = new ArrayList<Long>();
        var olderIds = new ArrayList<Long>();
        for (int i = 1; i <= 23; i++) {
            String account = createAccount("MEMBER");
            long submission = seedOwnSubmission(quiz, account);
            if (i % 2 == 0) {
                jdbc.update("UPDATE quiz_submission SET submit_time = '2026-01-01 00:00:00' WHERE id = ?", submission);
                newerIds.add(submission);
            } else {
                olderIds.add(submission);
            }
            if (i <= 3) {
                long unrelated = seedOwnSubmission(otherQuiz, account);
                jdbc.update("UPDATE quiz_submission SET submit_time = '2026-03-01 00:00:00' WHERE id = ?", unrelated);
            }
        }
        var expected = new ArrayList<>(newerIds.reversed());
        expected.addAll(olderIds.reversed());

        assertDirectoryPage(token, quiz, null, 1, expected.subList(0, 10));
        assertDirectoryPage(token, quiz, "2", 2, expected.subList(10, 20));
        assertDirectoryPage(token, quiz, "3", 3, expected.subList(20, 23));
        assertDirectoryPage(token, quiz, "4", 4, List.of());
        assertDirectoryPage(token, quiz, "2147483647", Integer.MAX_VALUE, List.of());
    }

    @Test
    void submissionDirectoryRejectsInvalidPagesAndReturnsAnEmptyPageWithoutResponses() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishedQuiz(manager, manager, 0);

        for (String invalid : List.of("0", "-2", "abc", "1.5", "2147483648")) {
            submissionDirectory(token, quiz, invalid).andExpect(status().isBadRequest())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.message").value("頁碼須為大於或等於 1 的整數"));
        }
        submissionDirectory(token, quiz, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    @Test
    void submissionDirectoryReturnsTheStoredSummaryAndKeepsHistoryWhenUnpublished() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        String respondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(manager, manager, 3);
        long submission = seedOwnSubmission(quiz, respondent);
        jdbc.update("UPDATE quiz_user SET name = '目前的會員姓名' WHERE account = ?", respondent);
        jdbc.update("""
                UPDATE quiz_submission SET updated_at = '2024-03-02 09:17:28.321', version = 7 WHERE id = ?
                """, submission);

        String response = content(submissionDirectory(token, quiz, "1").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].submissionId").value(submission))
                .andExpect(jsonPath("$.data.items[0].account").value(respondent))
                .andExpect(jsonPath("$.data.items[0].name").value("歷史作答"))
                .andExpect(jsonPath("$.data.items[0].submittedAt").value("2024-02-29T06:07:08Z"))
                .andExpect(jsonPath("$.data.items[0].updatedAt").value("2024-03-02T09:17:28.321Z"))
                .andExpect(jsonPath("$.data.items[0].submissionVersion").value(7))
                .andExpect(jsonPath("$.data.items[0].answers").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].email").doesNotExist()).andReturn());

        unpublish(token, quiz, UUID.randomUUID(), 3).andExpect(status().isOk());
        String historical = content(submissionDirectory(token, quiz, "1").andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(historical)).isEqualTo(json.readTree(response));
    }

    private void assertDirectoryPage(String token, long quiz, String requestedPage, int page, List<Long> expected)
            throws Exception {
        String response = content(submissionDirectory(token, quiz, requestedPage).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(23))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(expected.size())).andReturn());
        var items = json.readTree(response).get("data").get("items");
        var actual = new ArrayList<Long>();
        for (var item : items) {
            actual.add(item.get("submissionId").asLong());
        }
        assertThat(actual).containsExactlyElementsOf(expected);
    }

    private ResultActions submissionDirectory(String token, long quiz, String page) throws Exception {
        var request = get(SUBMISSION_DIRECTORY_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (page != null) {
            request.queryParam("page", page);
        }
        return mvc.perform(request);
    }

    @Test
    void submissionDetailOnlyAllowsTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String owner = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String respondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(creator, owner, 0);
        long submission = seedOwnSubmission(quiz, respondent);
        String ownerToken = issue(owner);

        mvc.perform(get(SUBMISSION_DETAIL_PATH, quiz, submission)).andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, respondent)) {
            submissionDetail(issue(denied), quiz, submission).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        for (String allowed : List.of(ownerToken, issue(superAdmin))) {
            submissionDetail(allowed, quiz, submission).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.data.submissionId").value(submission));
        }

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, quiz);
        submissionDetail(ownerToken, quiz, submission).andExpect(status().isForbidden());
        submissionDetail(issue(outsider), quiz, submission).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(respondent));
    }

    @Test
    void submissionDetailRejectsUnknownAndCrossQuizRecordsWithoutLeakingData() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(owner, owner, 0);
        long otherQuiz = createPublishedQuiz(owner, owner, 0);
        long otherSubmission = seedOwnSubmission(otherQuiz, respondent);

        for (String token : List.of(issue(owner), issue(createAccount("SUPER_ADMIN")))) {
            String missing = content(submissionDetail(token, quiz, Long.MAX_VALUE).andExpect(status().isNotFound())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.data").doesNotExist()).andReturn());
            String wrongQuiz = content(submissionDetail(token, quiz, otherSubmission).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.data").doesNotExist()).andReturn());
            assertThat(json.readTree(wrongQuiz)).isEqualTo(json.readTree(missing));
            submissionDetail(token, Long.MAX_VALUE, otherSubmission).andExpect(status().isNotFound());
            submissionDetail(token, otherQuiz, otherSubmission).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.quizId").value(otherQuiz))
                    .andExpect(jsonPath("$.data.submissionId").value(otherSubmission));
        }
        mvc.perform(get(SUBMISSION_DETAIL_PATH, quiz, "invalid").header(HttpHeaders.AUTHORIZATION, "Bearer " + issue(owner)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void submissionDetailReturnsSortedAnswersOriginalSnapshotsAndTheLatestVersionAndTimestamps() throws Exception {
        String owner = createAccount("ADMIN");
        String respondent = createAccount("MEMBER");
        String token = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 6);
        long text = seedQuestion(quiz, 9, "文字題", "TEXT", true);
        long multiple = seedQuestion(quiz, 5, "多選題", "MULTIPLE", true);
        long single = seedQuestion(quiz, 2, "單選題", "SINGLE", true);
        long later = seedOption(multiple, 7, "後面的選項");
        long earlier = seedOption(multiple, 1, "前面的選項");
        long chosen = seedOption(single, 3, "所選答案");
        String code = shareCode(quiz);
        String sent = content(submitAnswers(token, code, submissionBody(UUID.randomUUID(), 6,
                List.of(textAnswer(text, "原文"), choiceAnswer(multiple, later, earlier), choiceAnswer(single, chosen))))
                .andExpect(status().isCreated()).andReturn());
        long submission = JsonPath.<Number>read(sent, "$.data.submissionId").longValue();
        String submittedAt = JsonPath.read(sent, "$.data.submittedAt");
        int age = Period.between(LocalDate.of(2000, 1, 1), LocalDate.now(ZoneId.of("Asia/Taipei"))).getYears();
        jdbc.update("UPDATE quiz_user SET name = '新姓名', phone = '0911111111', email = ?, birth_date = '2002-02-02' WHERE account = ?",
                respondent + ".changed@example.invalid", respondent);

        String editedText = "  修改後文字\n保留空格  ";
        String edit = content(editOwnSubmission(token, code, editOwnBody(UUID.randomUUID(), 6, 0, List.of(
                textAnswer(text, editedText), choiceAnswer(multiple, later, earlier), choiceAnswer(single, chosen))))
                .andExpect(status().isOk()).andReturn());
        String updatedAt = JsonPath.read(edit, "$.data.updatedAt");

        submissionDetail(issue(owner), quiz, submission).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(submission))
                .andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.account").value(respondent))
                .andExpect(jsonPath("$.data.snapshot.name").value("題目測試"))
                .andExpect(jsonPath("$.data.snapshot.phone").value("0900000000"))
                .andExpect(jsonPath("$.data.snapshot.email").value(respondent + "@example.invalid"))
                .andExpect(jsonPath("$.data.snapshot.age").value(age))
                .andExpect(jsonPath("$.data.submittedAt").value(submittedAt))
                .andExpect(jsonPath("$.data.updatedAt").value(updatedAt))
                .andExpect(jsonPath("$.data.submissionVersion").value(1))
                .andExpect(jsonPath("$.data.answers.length()").value(4))
                .andExpect(jsonPath("$.data.answers[0].questionId").value(single))
                .andExpect(jsonPath("$.data.answers[0].questionNo").value(2))
                .andExpect(jsonPath("$.data.answers[0].questionTitle").value("單選題"))
                .andExpect(jsonPath("$.data.answers[0].questionType").value("SINGLE"))
                .andExpect(jsonPath("$.data.answers[0].selectedOptionId").value(chosen))
                .andExpect(jsonPath("$.data.answers[0].selectedOptionText").value("所選答案"))
                .andExpect(jsonPath("$.data.answers[0].answerText").doesNotExist())
                .andExpect(jsonPath("$.data.answers[1].questionId").value(multiple))
                .andExpect(jsonPath("$.data.answers[1].questionNo").value(5))
                .andExpect(jsonPath("$.data.answers[1].questionType").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.answers[1].selectedOptionId").value(earlier))
                .andExpect(jsonPath("$.data.answers[1].selectedOptionText").value("前面的選項"))
                .andExpect(jsonPath("$.data.answers[2].questionId").value(multiple))
                .andExpect(jsonPath("$.data.answers[2].selectedOptionId").value(later))
                .andExpect(jsonPath("$.data.answers[2].selectedOptionText").value("後面的選項"))
                .andExpect(jsonPath("$.data.answers[3].questionId").value(text))
                .andExpect(jsonPath("$.data.answers[3].questionType").value("TEXT"))
                .andExpect(jsonPath("$.data.answers[3].selectedOptionId").doesNotExist())
                .andExpect(jsonPath("$.data.answers[3].selectedOptionText").doesNotExist())
                .andExpect(jsonPath("$.data.answers[3].answerText").value(editedText));
    }

    @Test
    void submissionDetailReturnsEmptyAnswersAndKeepsTheHistoryAfterUnpublish() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        String respondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(owner, owner, 2);
        long submission = seedOwnSubmission(quiz, respondent);
        jdbc.update("""
                UPDATE quiz_submission SET updated_at = '2024-03-02 09:17:28.321', version = 7 WHERE id = ?
                """, submission);

        String original = content(submissionDetail(token, quiz, submission).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answers.length()").value(0))
                .andExpect(jsonPath("$.data.submittedAt").value("2024-02-29T06:07:08Z"))
                .andExpect(jsonPath("$.data.updatedAt").value("2024-03-02T09:17:28.321Z"))
                .andExpect(jsonPath("$.data.submissionVersion").value(7)).andReturn());
        unpublish(token, quiz, UUID.randomUUID(), 2).andExpect(status().isOk());
        String historical = content(submissionDetail(token, quiz, submission).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(historical)).isEqualTo(json.readTree(original));
    }

    private ResultActions submissionDetail(String token, long quiz, long submission) throws Exception {
        return mvc.perform(get(SUBMISSION_DETAIL_PATH, quiz, submission).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void submissionCsvOnlyAllowsTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        long quiz = createPublishedQuiz(creator, manager, 0);
        seedOwnSubmission(quiz, member);
        String managerToken = issue(manager);

        mvc.perform(get(SUBMISSION_CSV_PATH, quiz)).andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            submissionCsv(issue(denied), quiz).andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        for (String allowed : List.of(managerToken, issue(superAdmin))) {
            submissionCsv(allowed, quiz).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().exists(HttpHeaders.CONTENT_DISPOSITION));
        }
        submissionCsv(issue(superAdmin), Long.MAX_VALUE).andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        mvc.perform(get(SUBMISSION_CSV_PATH, "invalid").header(HttpHeaders.AUTHORIZATION, "Bearer " + managerToken))
                .andExpect(status().isBadRequest());

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, quiz);
        submissionCsv(managerToken, quiz).andExpect(status().isForbidden());
        submissionCsv(issue(outsider), quiz).andExpect(status().isOk());
    }

    @Test
    void submissionCsvDownloadsUtf8ForOnlyTheRequestedQuizAndOmitsSnapshotContacts() throws Exception {
        String manager = createAccount("ADMIN");
        String first = createAccount("MEMBER");
        String second = createAccount("MEMBER");
        String otherRespondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(manager, manager, 0);
        long otherQuiz = createPublishedQuiz(manager, manager, 0);
        long text = seedQuestion(quiz, 8, "文字,「提問」", "TEXT", false);
        long multiple = seedQuestion(quiz, 2, "多選", "MULTIPLE", false);
        long later = seedOption(multiple, 4, "後面");
        long earlier = seedOption(multiple, 1, "前面");
        long firstSubmission = seedOwnSubmission(quiz, first);
        long secondSubmission = seedOwnSubmission(quiz, second);
        long unrelated = seedOwnSubmission(otherQuiz, otherRespondent);
        long otherQuestion = seedQuestion(otherQuiz, 2, "其他問卷題目", "TEXT", false);
        seedOwnAnswer(unrelated, otherQuestion, null, "其他問卷答案");
        seedOwnAnswer(firstSubmission, text, null, "=2+2");
        seedOwnAnswer(secondSubmission, text, null, "中文,\"引號\"\n下一行");
        seedOwnAnswer(secondSubmission, multiple, later, null);
        seedOwnAnswer(secondSubmission, multiple, earlier, null);
        jdbc.update("""
                UPDATE quiz_submission SET name_snapshot = '填答時姓名', age_snapshot = 36,
                    updated_at = '2024-03-02 09:17:28.321', version = 3
                WHERE id = ?
                """, secondSubmission);
        jdbc.update("UPDATE quiz_user SET name = '目前會員姓名' WHERE account = ?", second);
        jdbc.update("UPDATE quiz_submission SET submit_time = '2026-01-01 00:00:00' WHERE id = ?", unrelated);

        MvcResult result = submissionCsv(issue(manager), quiz).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"quiz-" + quiz + "-submissions.csv\""))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store")).andReturn();
        assertThat(MediaType.parseMediaType(result.getResponse().getContentType()))
                .isEqualTo(new MediaType("text", "csv", StandardCharsets.UTF_8));
        String expected = "\uFEFF\"submissionId\",\"account\",\"name\",\"age\",\"submittedAt\",\"updatedAt\","
                + "\"submissionVersion\",\"Q1 文字題\",\"Q2 多選\",\"Q8 文字,「提問」\"\r\n"
                + "\"%d\",\"%s\",\"填答時姓名\",\"36\",\"2024-02-29T06:07:08Z\",\"2024-03-02T09:17:28.321Z\","
                + "\"3\",\"\",\"前面\n後面\",\"中文,\"\"引號\"\"\n下一行\"\r\n"
                + "\"%d\",\"%s\",\"歷史作答\",\"24\",\"2024-02-29T06:07:08Z\",\"2024-02-29T06:07:08Z\","
                + "\"0\",\"\",\"\",\"'=2+2\"\r\n";
        byte[] csv = result.getResponse().getContentAsByteArray();
        assertThat(new String(csv, StandardCharsets.UTF_8)).isEqualTo(
                expected.formatted(secondSubmission, second, firstSubmission, first));

        String output = new String(csv, StandardCharsets.UTF_8);
        assertThat(output).doesNotContain("phone", "email", "0900000000", first + "@example.invalid",
                second + "@example.invalid", otherRespondent, "其他問卷答案", "目前會員姓名");
    }

    @Test
    void submissionCsvReturnsOnlyTheHeaderWhenTheQuizHasNoResponses() throws Exception {
        String owner = createAccount("ADMIN");
        long quiz = createPublishedQuiz(owner, owner, 0);
        seedOption(seedQuestion(quiz, 4, "單選題", "SINGLE", false), 1, "甲");

        MvcResult result = submissionCsv(issue(owner), quiz).andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.CONTENT_DISPOSITION)).andReturn();
        assertThat(content(result)).isEqualTo("\uFEFF\"submissionId\",\"account\",\"name\",\"age\","
                + "\"submittedAt\",\"updatedAt\",\"submissionVersion\",\"Q1 文字題\",\"Q4 單選題\"\r\n");
    }

    @Test
    void submissionCsvCanExportUnpublishedHistoryButRejectsQuizzesInTrash() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createPublishedQuiz(owner, owner, 7);
        seedOwnSubmission(quiz, createAccount("MEMBER"));
        String before = content(submissionCsv(ownerToken, quiz).andExpect(status().isOk()).andReturn());

        unpublish(ownerToken, quiz, UUID.randomUUID(), 7).andExpect(status().isOk());
        String after = content(submissionCsv(ownerToken, quiz).andExpect(status().isOk()).andReturn());
        assertThat(after).isEqualTo(before);

        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3), deleted_by = ? WHERE id = ?", owner, quiz);
        for (String token : List.of(ownerToken, superToken)) {
            submissionCsv(token, quiz).andExpect(status().isConflict())
                    .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
    }

    private ResultActions submissionCsv(String token, long quiz) throws Exception {
        return mvc.perform(get(SUBMISSION_CSV_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .accept("text/csv"));
    }

    @Test
    void trashQuizOnlyAllowsTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        String managerToken = issue(manager);
        long quiz = createPublishedQuiz(creator, manager, 5);
        long draft = createPublishableQuiz(creator, manager, 0);
        UUID operation = UUID.randomUUID();

        mvc.perform(post(TRASH_PATH, quiz).contentType(MediaType.APPLICATION_JSON).content(publishBody(operation, 5)))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            trashQuiz(issue(denied), quiz, operation, 5).andExpect(status().isForbidden());
        }
        trashQuiz(managerToken, Long.MAX_VALUE, operation, 5).andExpect(status().isNotFound());
        assertTrashState(quiz, true, null, 5, 0);

        trashQuiz(managerToken, quiz, operation, 5).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deletedBy").value(manager));
        trashQuiz(issue(superAdmin), draft, operation, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deletedBy").value(superAdmin));
        assertTrashState(quiz, false, manager, 6, 1);
        assertTrashState(draft, false, superAdmin, 1, 1);

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, quiz);
        trashQuiz(managerToken, quiz, operation, 5).andExpect(status().isForbidden());
        assertTrashState(quiz, false, manager, 6, 1);
    }

    @Test
    void trashQuizStopsNewAnswersEditsAndCsvButPreservesAllExistingRecordsForThirtyDays() throws Exception {
        String manager = createAccount("ADMIN");
        String managerToken = issue(manager);
        String respondent = createAccount("MEMBER");
        String memberToken = issue(respondent);
        String newMemberToken = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(manager, manager, 7);
        String code = shareCode(quiz);
        long single = seedQuestion(quiz, 2, "單選", "SINGLE", true);
        long selected = seedOption(single, 1, "所選答案");
        seedOption(single, 2, "另一個選項");
        long text = seedQuestion(quiz, 3, "文字", "TEXT", false);
        var answers = List.of(choiceAnswer(single, selected), textAnswer(text, "既有答案"));
        String receipt = content(submitAnswers(memberToken, code, submissionBody(UUID.randomUUID(), 7, answers))
                .andExpect(status().isCreated()).andReturn());
        long submission = JsonPath.<Number>read(receipt, "$.data.submissionId").longValue();
        String questionSql = "SELECT * FROM question WHERE quiz_id = ? ORDER BY id";
        String optionSql = "SELECT * FROM question_option WHERE question_id = ? ORDER BY id";
        String mainSql = "SELECT * FROM quiz_submission WHERE quiz_id = ? ORDER BY id";
        String answerSql = "SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id";
        var questions = jdbc.queryForList(questionSql, quiz);
        var options = jdbc.queryForList(optionSql, single);
        var submissions = jdbc.queryForList(mainSql, quiz);
        var storedAnswers = jdbc.queryForList(answerSql, submission);
        readAnswerForm(newMemberToken, code).andExpect(status().isOk());
        submissionCsv(managerToken, quiz).andExpect(status().isOk());

        UUID operation = UUID.randomUUID();
        String result = content(trashQuiz(managerToken, quiz, operation, 7).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(quiz))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.version").value(8))
                .andExpect(jsonPath("$.data.deletedBy").value(manager)).andReturn());
        String deletedAt = JsonPath.read(result, "$.data.deletedAt");
        String expiresAt = JsonPath.read(result, "$.data.expiresAt");
        assertThat(Instant.parse(expiresAt)).isEqualTo(Instant.parse(deletedAt).plus(Duration.ofDays(30)));
        assertUtcTimes(quiz, manager, operation, deletedAt);
        String storedDeletion = jdbc.queryForObject(
                "SELECT DATE_FORMAT(deleted_at, '%Y-%m-%dT%H:%i:%s.%f') FROM quiz WHERE id = ?", String.class, quiz);
        assertThat(LocalDateTime.parse(storedDeletion).toInstant(ZoneOffset.UTC)).isEqualTo(Instant.parse(deletedAt));

        readAnswerForm(newMemberToken, code).andExpect(status().isNotFound());
        submitAnswers(newMemberToken, code, submissionBody(UUID.randomUUID(), 8, answers))
                .andExpect(status().isNotFound());
        editOwnSubmission(memberToken, code, editOwnBody(UUID.randomUUID(), 8, 0, answers))
                .andExpect(status().isNotFound());
        submissionCsv(managerToken, quiz).andExpect(status().isConflict())
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));

        assertTrashState(quiz, false, manager, 8, 1);
        assertThat(shareCode(quiz)).isEqualTo(code);
        assertThat(jdbc.queryForList(questionSql, quiz)).isEqualTo(questions);
        assertThat(jdbc.queryForList(optionSql, single)).isEqualTo(options);
        assertThat(jdbc.queryForList(mainSql, quiz)).isEqualTo(submissions);
        assertThat(jdbc.queryForList(answerSql, submission)).isEqualTo(storedAnswers);
        readOwnSubmission(memberToken, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(submission));
    }

    @Test
    void trashQuizDetectsStaleVersionsAndConcurrentReplaysKeepTheOriginalDeadline() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishedQuiz(manager, manager, 4);
        UUID operation = UUID.randomUUID();
        trashQuiz(token, quiz, operation, 3).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertTrashState(quiz, true, null, 4, 0);

        var concurrent = race(() -> trashQuiz(token, quiz, operation, 4), () -> trashQuiz(token, quiz, operation, 4));
        assertThat(concurrent).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        String original = content(concurrent.getFirst());
        assertThat(json.readTree(content(concurrent.getLast()))).isEqualTo(json.readTree(original));
        String deletedAt = JsonPath.read(original, "$.data.deletedAt");
        String expiresAt = JsonPath.read(original, "$.data.expiresAt");
        assertThat(Instant.parse(expiresAt)).isEqualTo(Instant.parse(deletedAt).plus(Duration.ofDays(30)));

        trashQuiz(token, quiz, operation, 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        trashQuiz(token, quiz, UUID.randomUUID(), 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷已移入垃圾桶"));
        publish(token, quiz, operation, 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        trashQuiz(token, quiz, operation, 4).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deletedAt").value(deletedAt))
                .andExpect(jsonPath("$.data.expiresAt").value(expiresAt))
                .andExpect(jsonPath("$.data.version").value(5));
        assertTrashState(quiz, false, manager, 5, 1);
        assertUtcTimes(quiz, manager, operation, deletedAt);
    }

    @Test
    void trashQuizConcurrentManagerAndSuperAdminWithDifferentOperationsCommitOnlyOnce() throws Exception {
        String manager = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String managerToken = issue(manager);
        String superToken = issue(superAdmin);
        long quiz = createPublishedQuiz(manager, manager, 4);

        var concurrent = race(() -> trashQuiz(managerToken, quiz, UUID.randomUUID(), 4),
                () -> trashQuiz(superToken, quiz, UUID.randomUUID(), 4));
        assertThat(concurrent).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        String actor = concurrent.getFirst().getResponse().getStatus() == 200 ? manager : superAdmin;
        assertTrashState(quiz, false, actor, 5, 1);
    }

    @Test
    void trashQuizLeavesStateUnchangedWhenMysqlRejectsTheVersionUpdate() {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishedQuiz(manager, manager, Long.MAX_VALUE);

        assertThatThrownBy(() -> trashQuiz(token, quiz, UUID.randomUUID(), Long.MAX_VALUE))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("BIGINT value is out of range");
        assertTrashState(quiz, true, null, Long.MAX_VALUE, 0);
    }

    private ResultActions trashQuiz(String token, long quiz, UUID operation, long version) throws Exception {
        return mvc.perform(post(TRASH_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(publishBody(operation, version)));
    }

    private void assertTrashState(long quiz, boolean published, String actor, long version, int operations) {
        var state = jdbc.queryForObject("""
                SELECT is_published, deleted_at, deleted_by, version FROM quiz WHERE id = ?
                """, (row, index) -> new TrashState(row.getBoolean("is_published"), row.getObject("deleted_at") != null,
                row.getString("deleted_by"), row.getLong("version")), quiz);
        assertThat(state).isEqualTo(new TrashState(published, actor != null, actor, version));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE action = 'TRASH' AND quiz_id = ?
                """, Integer.class, quiz)).isEqualTo(operations);
    }

    private record TrashState(boolean published, boolean deleted, String actor, long version) {
    }

    @Test
    void restoreQuizOnlyAllowsTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String superAdmin = createAccount("SUPER_ADMIN");
        String member = createAccount("MEMBER");
        String managerToken = issue(manager);
        String superToken = issue(superAdmin);
        long quiz = createPublishedQuiz(creator, manager, 4);
        long secondQuiz = createPublishableQuiz(creator, manager, 0);
        trashQuiz(managerToken, quiz, UUID.randomUUID(), 4).andExpect(status().isOk());
        trashQuiz(managerToken, secondQuiz, UUID.randomUUID(), 0).andExpect(status().isOk());
        UUID operation = UUID.randomUUID();

        mvc.perform(post(RESTORE_PATH, quiz).contentType(MediaType.APPLICATION_JSON).content(publishBody(operation, 5)))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            restoreQuiz(issue(denied), quiz, operation, 5).andExpect(status().isForbidden());
        }
        restoreQuiz(superToken, Long.MAX_VALUE, operation, 5).andExpect(status().isNotFound());
        assertRestoreState(quiz, manager, 5, 0);

        restoreQuiz(managerToken, quiz, operation, 5).andExpect(status().isOk());
        restoreQuiz(superToken, secondQuiz, operation, 1).andExpect(status().isOk());
        assertRestoreState(quiz, null, 6, 1);
        assertRestoreState(secondQuiz, null, 2, 1);

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, quiz);
        restoreQuiz(managerToken, quiz, operation, 5).andExpect(status().isForbidden());
        assertRestoreState(quiz, null, 6, 1);
    }

    @Test
    void restoreQuizEnforcesTheThirtyDayCutoffAndRejectsQuizzesOutsideTrash() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long within = createPublishableQuiz(manager, manager, 0);
        long cutoff = createPublishableQuiz(manager, manager, 0);
        long expired = createPublishableQuiz(manager, manager, 0);
        long ordinary = createPublishableQuiz(manager, manager, 0);
        for (long quiz : List.of(within, cutoff, expired)) {
            trashQuiz(token, quiz, UUID.randomUUID(), 0).andExpect(status().isOk());
        }
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3) - INTERVAL 30 DAY + INTERVAL 5 MINUTE WHERE id = ?",
                within);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3) - INTERVAL 30 DAY WHERE id = ?", cutoff);
        jdbc.update("UPDATE quiz SET deleted_at = UTC_TIMESTAMP(3) - INTERVAL 31 DAY WHERE id = ?", expired);

        restoreQuiz(token, within, UUID.randomUUID(), 1).andExpect(status().isOk());
        assertRestoreState(within, null, 2, 1);
        restoreQuiz(token, cutoff, UUID.randomUUID(), 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("僅能還原移入垃圾桶未滿 30 天的問卷"));
        restoreQuiz(superToken, expired, UUID.randomUUID(), 1).andExpect(status().isConflict());
        restoreQuiz(token, ordinary, UUID.randomUUID(), 0).andExpect(status().isConflict());
        assertRestoreState(cutoff, manager, 1, 0);
        assertRestoreState(expired, manager, 1, 0);
        assertRestoreState(ordinary, null, 0, 0);
    }

    @Test
    void restoreQuizKeepsTheSameShareCodeQuestionsOptionsAndAnswersAndRequiresRepublishing() throws Exception {
        String manager = createAccount("ADMIN");
        String managerToken = issue(manager);
        String respondent = createAccount("MEMBER");
        String memberToken = issue(respondent);
        long quiz = createPublishedQuiz(manager, manager, 5);
        long text = seedQuestion(quiz, 2, "文字", "TEXT", true);
        long choice = seedQuestion(quiz, 3, "單選", "SINGLE", true);
        long selected = seedOption(choice, 1, "甲");
        seedOption(choice, 2, "乙");
        String code = shareCode(quiz);
        var answers = List.of(textAnswer(text, "既有答案"), choiceAnswer(choice, selected));
        String submitted = content(submitAnswers(memberToken, code, submissionBody(UUID.randomUUID(), 5, answers))
                .andExpect(status().isCreated()).andReturn());
        long submission = JsonPath.<Number>read(submitted, "$.data.submissionId").longValue();
        String questionsSql = "SELECT * FROM question WHERE quiz_id = ? ORDER BY id";
        String optionsSql = "SELECT * FROM question_option WHERE question_id = ? ORDER BY id";
        String submissionSql = "SELECT * FROM quiz_submission WHERE id = ?";
        String answersSql = "SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id";
        var questionsBefore = jdbc.queryForList(questionsSql, quiz);
        var optionsBefore = jdbc.queryForList(optionsSql, choice);
        var submissionBefore = jdbc.queryForMap(submissionSql, submission);
        var answersBefore = jdbc.queryForList(answersSql, submission);

        trashQuiz(managerToken, quiz, UUID.randomUUID(), 5).andExpect(status().isOk());
        readDraft(managerToken, quiz).andExpect(status().isConflict());
        UUID operation = UUID.randomUUID();
        String restored = content(restoreQuiz(managerToken, quiz, operation, 6).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(quiz))
                .andExpect(jsonPath("$.data.shareCode").value(code))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.version").value(7)).andReturn());
        assertRestoreState(quiz, null, 7, 1);
        assertUtcTimes(quiz, manager, operation, JsonPath.read(restored, "$.data.updatedAt"));
        readDraft(managerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.questionsEditable").value(false));
        readAnswerForm(memberToken, code).andExpect(status().isNotFound());

        assertThat(shareCode(quiz)).isEqualTo(code);
        assertThat(jdbc.queryForList(questionsSql, quiz)).isEqualTo(questionsBefore);
        assertThat(jdbc.queryForList(optionsSql, choice)).isEqualTo(optionsBefore);
        assertThat(jdbc.queryForMap(submissionSql, submission)).isEqualTo(submissionBefore);
        assertThat(jdbc.queryForList(answersSql, submission)).isEqualTo(answersBefore);
        readOwnSubmission(memberToken, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(submission));

        publish(managerToken, quiz, UUID.randomUUID(), 7).andExpect(status().isOk());
        readAnswerForm(memberToken, code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(8));
    }

    @Test
    void restoreQuizRejectsStaleVersionsAndConcurrentRetriesIncrementOnlyOnce() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishedQuiz(manager, manager, 3);
        trashQuiz(token, quiz, UUID.randomUUID(), 3).andExpect(status().isOk());
        UUID operation = UUID.randomUUID();
        restoreQuiz(token, quiz, operation, 3).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertRestoreState(quiz, manager, 4, 0);

        var concurrent = race(() -> restoreQuiz(token, quiz, operation, 4), () -> restoreQuiz(token, quiz, operation, 4));
        assertThat(concurrent).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        var original = json.readTree(content(concurrent.getFirst()));
        assertThat(json.readTree(content(concurrent.getLast()))).isEqualTo(original);
        restoreQuiz(token, quiz, operation, 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        restoreQuiz(token, quiz, UUID.randomUUID(), 5).andExpect(status().isConflict());
        trashQuiz(token, quiz, operation, 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));

        String retry = content(restoreQuiz(token, quiz, operation, 4).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(5)).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(original);
        assertRestoreState(quiz, null, 5, 1);
    }

    @Test
    void restoreQuizManagerAndSuperAdminWithDistinctOperationsCommitOnlyOnce() throws Exception {
        String manager = createAccount("ADMIN");
        String managerToken = issue(manager);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createPublishedQuiz(manager, manager, 4);
        trashQuiz(managerToken, quiz, UUID.randomUUID(), 4).andExpect(status().isOk());

        var concurrent = race(() -> restoreQuiz(managerToken, quiz, UUID.randomUUID(), 5),
                () -> restoreQuiz(superToken, quiz, UUID.randomUUID(), 5));
        assertThat(concurrent).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        assertRestoreState(quiz, null, 6, 1);
    }

    private ResultActions restoreQuiz(String token, long quiz, UUID operation, long version) throws Exception {
        return mvc.perform(post(RESTORE_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(publishBody(operation, version)));
    }

    private void assertRestoreState(long quiz, String deletedBy, long version, int operations) {
        var state = jdbc.queryForObject("""
                SELECT is_published, deleted_at, deleted_by, version FROM quiz WHERE id = ?
                """, (row, index) -> new TrashState(row.getBoolean("is_published"), row.getObject("deleted_at") != null,
                row.getString("deleted_by"), row.getLong("version")), quiz);
        assertThat(state).isEqualTo(new TrashState(false, deletedBy != null, deletedBy, version));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE action = 'RESTORE' AND quiz_id = ?
                """, Integer.class, quiz)).isEqualTo(operations);
    }

    @Test
    void purgeQuizRequiresTheAuthorizedCreatorOrSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        String creatorToken = issue(creator);
        String managerToken = issue(manager);
        String superToken = issue(superAdmin);
        long ownQuiz = createPublishedQuiz(creator, creator, 0);
        long transferred = createPublishedQuiz(creator, manager, 0);
        long afterDemotion = createPublishedQuiz(creator, creator, 0);
        trashQuiz(creatorToken, ownQuiz, UUID.randomUUID(), 0).andExpect(status().isOk());
        trashQuiz(managerToken, transferred, UUID.randomUUID(), 0).andExpect(status().isOk());
        trashQuiz(creatorToken, afterDemotion, UUID.randomUUID(), 0).andExpect(status().isOk());

        UUID operation = UUID.randomUUID();
        String request = purgeBody(operation, 1, "題目測試");
        mvc.perform(post(PURGE_PATH, transferred).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());
        for (String token : List.of(creatorToken, managerToken, issue(outsider), issue(member))) {
            purgeQuiz(token, transferred, request).andExpect(status().isForbidden());
        }
        assertTrashState(transferred, false, manager, 1, 1);
        purgeQuiz(creatorToken, ownQuiz, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(ownQuiz));
        purgeQuiz(superToken, transferred, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(transferred));

        jdbc.update("UPDATE quiz_user SET role = 'MEMBER' WHERE account = ?", creator);
        purgeQuiz(creatorToken, afterDemotion, purgeBody(UUID.randomUUID(), 1, "題目測試"))
                .andExpect(status().isForbidden());
        assertTrashState(afterDemotion, false, creator, 1, 1);
        purgeQuiz(superToken, afterDemotion, purgeBody(UUID.randomUUID(), 1, "題目測試"))
                .andExpect(status().isOk());
    }

    @Test
    void purgeQuizRequiresTrashExactTitleAndCurrentVersion() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        long quiz = createPublishedQuiz(owner, owner, 9);
        String title = "問卷 Survey";
        jdbc.update("UPDATE quiz SET title = ? WHERE id = ?", title, quiz);
        UUID operation = UUID.randomUUID();

        purgeQuiz(token, quiz, purgeBody(operation, 9, title)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("僅能永久刪除垃圾桶中的問卷"));
        trashQuiz(token, quiz, UUID.randomUUID(), 9).andExpect(status().isOk());
        purgeQuiz(token, quiz, purgeBody(operation, 9, title)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        for (String invalid : List.of("問卷 survey", " " + title, title + " ", "其他名稱")) {
            purgeQuiz(token, quiz, purgeBody(operation, 10, invalid)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("輸入的問卷名稱不符"));
        }
        purgeQuiz(token, quiz, publishBody(operation, 10)).andExpect(status().isBadRequest());
        assertTrashState(quiz, false, owner, 10, 1);

        purgeQuiz(token, quiz, purgeBody(operation, 10, title)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz WHERE id = ?", Integer.class, quiz)).isZero();
    }

    @Test
    void purgeQuizRemovesOnlyTheTargetAndKeepsAMinimalUtcReceipt() throws Exception {
        String owner = createAccount("ADMIN");
        String ownerToken = issue(owner);
        String respondent = createAccount("MEMBER");
        String memberToken = issue(respondent);
        long quiz = createPublishedQuiz(owner, owner, 4);
        long other = createPublishedQuiz(owner, owner, 0);
        long choice = seedQuestion(quiz, 2, "單選題", "SINGLE", true);
        long selected = seedOption(choice, 1, "甲");
        long alternate = seedOption(choice, 2, "乙");
        long text = seedQuestion(quiz, 3, "文字題", "TEXT", true);
        long otherQuestion = seedQuestion(other, 2, "保留題目", "SINGLE", true);
        long otherOption = seedOption(otherQuestion, 1, "保留選項");
        String code = shareCode(quiz);
        String result = content(submitAnswers(memberToken, code, submissionBody(UUID.randomUUID(), 4, List.of(
                choiceAnswer(choice, selected), textAnswer(text, "應一併刪除的答案"))))
                .andExpect(status().isCreated()).andReturn());
        long submission = JsonPath.<Number>read(result, "$.data.submissionId").longValue();
        String otherResult = content(submitAnswers(memberToken, shareCode(other),
                submissionBody(UUID.randomUUID(), 0, List.of(choiceAnswer(otherQuestion, otherOption))))
                .andExpect(status().isCreated()).andReturn());
        long otherSubmission = JsonPath.<Number>read(otherResult, "$.data.submissionId").longValue();
        trashQuiz(ownerToken, quiz, UUID.randomUUID(), 4).andExpect(status().isOk());
        UUID operation = UUID.randomUUID();
        String deleted = content(purgeQuiz(ownerToken, quiz, purgeBody(operation, 5, "題目測試"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(quiz)).andReturn());

        assertPurgedRows(quiz, choice, text, selected, alternate, submission);
        assertSubmissionState(other, 1, 1, 1);
        assertQuestionAndOptionCounts(other, 2, 1, 0);
        readOwnSubmission(memberToken, shareCode(other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(otherSubmission));
        readAnswerForm(memberToken, code).andExpect(status().isNotFound());
        readOwnSubmission(memberToken, code).andExpect(status().isNotFound());
        readDraft(ownerToken, quiz).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_user WHERE account = ?", Integer.class, respondent))
                .isEqualTo(1);

        var receipts = jdbc.queryForList("""
                SELECT user_account, operation_id, action, result_json,
                       DATE_FORMAT(completed_at, '%Y-%m-%dT%H:%i:%s.%f') AS stored_completion
                FROM quiz_operation WHERE quiz_id = ?
                """, quiz);
        assertThat(receipts).hasSize(1);
        var receipt = receipts.getFirst();
        assertThat(receipt).containsEntry("user_account", owner).containsEntry("operation_id", operation.toString())
                .containsEntry("action", "PURGE");
        var data = json.readTree(deleted).get("data");
        assertThat(data.size()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT trigger_source FROM quiz_purge_receipt WHERE quiz_id = ?",
                String.class, quiz)).isEqualTo("MANUAL");
        assertThat(jdbc.queryForObject("SELECT purged_at FROM quiz_purge_receipt WHERE quiz_id = ?",
                LocalDateTime.class, quiz).toInstant(ZoneOffset.UTC))
                .isEqualTo(Instant.parse(JsonPath.read(deleted, "$.data.purgedAt")));
        assertThat(json.readTree((String) receipt.get("result_json"))).isEqualTo(data);
        assertThat(LocalDateTime.parse((String) receipt.get("stored_completion")).toInstant(ZoneOffset.UTC))
                .isEqualTo(Instant.parse(JsonPath.read(deleted, "$.data.purgedAt")));
    }

    @Test
    void purgeQuizConcurrentRetriesAndLaterReplayReturnTheSameReceipt() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createPublishedQuiz(owner, owner, 0);
        trashQuiz(token, quiz, UUID.randomUUID(), 0).andExpect(status().isOk());
        UUID operation = UUID.randomUUID();
        String request = purgeBody(operation, 1, "題目測試");

        var results = race(() -> purgeQuiz(token, quiz, request), () -> purgeQuiz(token, quiz, request));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        var receipt = json.readTree(content(results.getFirst()));
        assertThat(json.readTree(content(results.getLast()))).isEqualTo(receipt);
        String retry = content(purgeQuiz(token, quiz, request).andExpect(status().isOk()).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(receipt);
        purgeQuiz(token, quiz, purgeBody(operation, 2, "題目測試")).andExpect(status().isConflict());
        purgeQuiz(token, quiz, purgeBody(operation, 1, "其他問卷名稱")).andExpect(status().isConflict());
        purgeQuiz(superToken, quiz, request).andExpect(status().isNotFound());
        purgeQuiz(token, quiz, purgeBody(UUID.randomUUID(), 1, "題目測試")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'PURGE'",
                Integer.class, quiz)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT trigger_source FROM quiz_purge_receipt WHERE quiz_id = ?",
                String.class, quiz)).containsExactly("MANUAL");
    }

    @Test
    void purgeQuizRollsBackAllDeletedRowsWhenReceiptWriteFails() throws Exception {
        String owner = createAccount("ADMIN");
        String token = issue(owner);
        String respondent = createAccount("MEMBER");
        long quiz = createPublishedQuiz(owner, owner, 0);
        long choice = seedQuestion(quiz, 2, "單選題", "SINGLE", true);
        long selected = seedOption(choice, 1, "甲");
        long alternate = seedOption(choice, 2, "乙");
        long text = seedQuestion(quiz, 3, "文字題", "TEXT", false);
        long submission = seedOwnSubmission(quiz, respondent);
        seedOwnAnswer(submission, choice, selected, null);
        seedOwnAnswer(submission, text, null, "應回滾保留的答案");
        trashQuiz(token, quiz, UUID.randomUUID(), 0).andExpect(status().isOk());

        String mainSql = "SELECT * FROM quiz WHERE id = ?";
        String questionsSql = "SELECT * FROM question WHERE quiz_id = ? ORDER BY id";
        String optionsSql = "SELECT * FROM question_option WHERE question_id = ? ORDER BY id";
        String submissionSql = "SELECT * FROM quiz_submission WHERE quiz_id = ? ORDER BY id";
        String answersSql = "SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id";
        String operationsSql = """
                SELECT user_account, operation_id, action, quiz_id, HEX(request_hash) AS request_hash_hex,
                       result_json, completed_at
                FROM quiz_operation WHERE quiz_id = ? ORDER BY user_account, operation_id
                """;
        var quizBefore = jdbc.queryForMap(mainSql, quiz);
        var questionsBefore = jdbc.queryForList(questionsSql, quiz);
        var optionsBefore = jdbc.queryForList(optionsSql, choice);
        var submissionsBefore = jdbc.queryForList(submissionSql, quiz);
        var answersBefore = jdbc.queryForList(answersSql, submission);
        var operationsBefore = jdbc.queryForList(operationsSql, quiz);
        UUID operation = UUID.randomUUID();

        doAnswer(call -> {
            assertPurgedRows(quiz, choice, text, selected, alternate, submission);
            assertThat(jdbc.queryForList(operationsSql, quiz)).isEmpty();
            jdbc.update("""
                    INSERT INTO quiz_operation (user_account, operation_id, action, quiz_id, request_hash,
                        result_json, completed_at)
                    VALUES (?, ?, 'PURGE', ?, UNHEX(REPEAT('00', 32)), '{}', UTC_TIMESTAMP(3))
                    """, "missing_" + UUID.randomUUID().toString().replace("-", ""), operation.toString(), quiz);
            throw new AssertionError("Expected MySQL to reject the receipt with its missing account");
        }).when(operationDao).save(any(QuizOperation.class));

        assertThatThrownBy(() -> purgeQuiz(token, quiz, purgeBody(operation, 1, "題目測試")))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("fk_quiz_operation_user");
        assertThat(jdbc.queryForMap(mainSql, quiz)).isEqualTo(quizBefore);
        assertThat(jdbc.queryForList(questionsSql, quiz)).isEqualTo(questionsBefore);
        assertThat(jdbc.queryForList(optionsSql, choice)).isEqualTo(optionsBefore);
        assertThat(jdbc.queryForList(submissionSql, quiz)).isEqualTo(submissionsBefore);
        assertThat(jdbc.queryForList(answersSql, submission)).isEqualTo(answersBefore);
        assertThat(jdbc.queryForList(operationsSql, quiz)).isEqualTo(operationsBefore);
    }

    private void assertPurgedRows(long quiz, long choice, long text, long selected, long alternate, long submission) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz WHERE id = ?", Integer.class, quiz)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question WHERE id IN (?, ?)", Integer.class, choice, text))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_option WHERE id IN (?, ?)", Integer.class,
                selected, alternate)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_submission WHERE quiz_id = ?", Integer.class, quiz))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz_answer_detail WHERE submission_id = ?", Integer.class,
                submission)).isZero();
    }

    private String purgeBody(UUID operation, long version, String title) {
        return json.writeValueAsString(Map.of("operationId", operation, "version", version, "confirmTitle", title));
    }

    private ResultActions purgeQuiz(String token, long quiz, String request) throws Exception {
        return mvc.perform(post(PURGE_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    @Test
    void trashDirectoryScopesAdminsToCurrentOwnershipAndSuperAdminsToAllTrashedQuizzes() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String other = createAccount("ADMIN");
        String managerToken = issue(manager);
        String creatorToken = issue(creator);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long inherited = createPublishedQuiz(creator, manager, 0);
        long own = createPublishableQuiz(manager, manager, 0);
        long unrelated = createPublishableQuiz(other, other, 0);
        long published = createPublishedQuiz(manager, manager, 0);
        trashQuiz(managerToken, inherited, UUID.randomUUID(), 0).andExpect(status().isOk());
        trashQuiz(managerToken, own, UUID.randomUUID(), 0).andExpect(status().isOk());
        trashQuiz(issue(other), unrelated, UUID.randomUUID(), 0).andExpect(status().isOk());

        mvc.perform(get(TRASH_DIRECTORY_PATH)).andExpect(status().isUnauthorized());
        trashDirectory(issue(createAccount("MEMBER")), null).andExpect(status().isForbidden());
        String scoped = content(trashDirectory(managerToken, null).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.totalItems").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(1)).andReturn());
        assertThat(trashDirectoryIds(scoped)).containsExactlyInAnyOrder(inherited, own)
                .doesNotContain(unrelated, published);
        trashDirectory(creatorToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(0));

        var allTrashed = jdbc.queryForList("""
                SELECT id FROM quiz WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC, id DESC
                """, Long.class);
        for (long fixture : List.of(inherited, own, unrelated)) {
            int index = allTrashed.indexOf(fixture);
            assertThat(index).isNotNegative();
            String page = Integer.toString(index / 10 + 1);
            trashDirectory(superToken, page).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalItems").value(allTrashed.size()))
                    .andExpect(jsonPath("$.data.items[" + index % 10 + "].id").value(fixture));
        }

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", other, inherited);
        trashDirectory(managerToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(own));
        String transferred = content(trashDirectory(issue(other), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(2)).andReturn());
        assertThat(trashDirectoryIds(transferred)).containsExactlyInAnyOrder(inherited, unrelated);
    }

    @Test
    void trashDirectoryPaginatesTenAtATimeAndSortsByDeletionTimeThenDescendingId() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        var newer = new ArrayList<Long>();
        var older = new ArrayList<Long>();
        for (int i = 0; i < 23; i++) {
            long quiz = createPublishableQuiz(manager, manager, 1);
            boolean recent = i % 2 == 0;
            jdbc.update("UPDATE quiz SET deleted_at = ?, deleted_by = ? WHERE id = ?",
                    recent ? LocalDateTime.of(2024, 3, 2, 1, 0) : LocalDateTime.of(2024, 3, 1, 1, 0), manager, quiz);
            (recent ? newer : older).add(quiz);
        }
        createPublishedQuiz(manager, manager, 0);
        var expected = new ArrayList<>(newer.reversed());
        expected.addAll(older.reversed());
        assertTrashDirectoryPage(token, null, 1, expected.subList(0, 10));
        assertTrashDirectoryPage(token, "2", 2, expected.subList(10, 20));
        assertTrashDirectoryPage(token, "3", 3, expected.subList(20, 23));
        assertTrashDirectoryPage(token, "4", 4, List.of());
        assertTrashDirectoryPage(token, "2147483647", Integer.MAX_VALUE, List.of());
    }

    @Test
    void trashDirectoryReturnsStoredUtcDeletionAndExpiryAndRemovesRestoredQuizzes() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishedQuiz(creator, manager, 5);
        String receipt = content(trashQuiz(token, quiz, UUID.randomUUID(), 5).andExpect(status().isOk()).andReturn());
        String deletedAt = JsonPath.read(receipt, "$.data.deletedAt");
        String expiresAt = JsonPath.read(receipt, "$.data.expiresAt");
        assertThat(Instant.parse(expiresAt)).isEqualTo(Instant.parse(deletedAt).plus(Duration.ofDays(30)));
        trashDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(quiz))
                .andExpect(jsonPath("$.data.items[0].title").value("題目測試"))
                .andExpect(jsonPath("$.data.items[0].createdBy").value(creator))
                .andExpect(jsonPath("$.data.items[0].ownerAccount").value(manager))
                .andExpect(jsonPath("$.data.items[0].version").value(6))
                .andExpect(jsonPath("$.data.items[0].deletedAt").value(deletedAt))
                .andExpect(jsonPath("$.data.items[0].expiresAt").value(expiresAt));

        long pendingPurge = createPublishableQuiz(manager, manager, 0);
        jdbc.update("UPDATE quiz SET deleted_at = '2024-02-29 06:07:08.321', deleted_by = ? WHERE id = ?",
                manager, pendingPurge);
        trashDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(2))
                .andExpect(jsonPath("$.data.items[1].id").value(pendingPurge))
                .andExpect(jsonPath("$.data.items[1].deletedAt").value("2024-02-29T06:07:08.321Z"))
                .andExpect(jsonPath("$.data.items[1].expiresAt").value("2024-03-30T06:07:08.321Z"));

        restoreQuiz(token, quiz, UUID.randomUUID(), 6).andExpect(status().isOk());
        trashDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(pendingPurge));
    }

    @Test
    void trashDirectoryRejectsInvalidPagesAndReturnsAnEmptyListForAnAdminWithoutTrash() throws Exception {
        String token = issue(createAccount("ADMIN"));
        for (String invalid : List.of("0", "-1", "x", "1.5", "2147483648")) {
            trashDirectory(token, invalid).andExpect(status().isBadRequest());
        }
        trashDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    private void assertTrashDirectoryPage(String token, String requestedPage, int page, List<Long> expected)
            throws Exception {
        String response = content(trashDirectory(token, requestedPage).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(23))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(expected.size())).andReturn());
        assertThat(trashDirectoryIds(response)).containsExactlyElementsOf(expected);
    }

    private List<Long> trashDirectoryIds(String response) {
        var ids = new ArrayList<Long>();
        for (var record : json.readTree(response).get("data").get("items")) {
            ids.add(record.get("id").asLong());
        }
        return ids;
    }

    private ResultActions trashDirectory(String token, String page) throws Exception {
        var request = get(TRASH_DIRECTORY_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (page != null) {
            request.queryParam("page", page);
        }
        return mvc.perform(request);
    }

    @Test
    void quizDirectoryScopesAdminsToCurrentOwnershipAndExcludesTrashForAllRoles() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String other = createAccount("ADMIN");
        String managerToken = issue(manager);
        String creatorToken = issue(creator);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long inherited = createPublishedQuiz(creator, manager, 0);
        long own = createPublishableQuiz(manager, manager, 0);
        long otherQuiz = createPublishableQuiz(other, other, 0);
        long trash = createPublishedQuiz(manager, manager, 0);
        trashQuiz(managerToken, trash, UUID.randomUUID(), 0).andExpect(status().isOk());

        mvc.perform(get(QUIZ_DIRECTORY_PATH)).andExpect(status().isUnauthorized());
        quizDirectory(issue(createAccount("MEMBER")), null).andExpect(status().isForbidden());
        String scoped = content(quizDirectory(managerToken, null).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.totalItems").value(2)).andReturn());
        assertThat(quizDirectoryIds(scoped)).containsExactlyInAnyOrder(inherited, own).doesNotContain(trash, otherQuiz);
        quizDirectory(creatorToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(0));

        var active = jdbc.queryForList("SELECT id FROM quiz WHERE deleted_at IS NULL ORDER BY updated_at DESC, id DESC",
                Long.class);
        assertThat(active).doesNotContain(trash);
        for (long id : List.of(inherited, own, otherQuiz)) {
            int index = active.indexOf(id);
            assertThat(index).isNotNegative();
            String page = Integer.toString(index / 10 + 1);
            String response = content(quizDirectory(superToken, page).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalItems").value(active.size())).andReturn());
            int start = index / 10 * 10;
            assertThat(quizDirectoryIds(response)).containsExactlyElementsOf(
                    active.subList(start, Math.min(start + 10, active.size())));
        }

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", other, inherited);
        quizDirectory(managerToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(own));
        String transferred = content(quizDirectory(issue(other), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalItems").value(2)).andReturn());
        assertThat(quizDirectoryIds(transferred)).containsExactlyInAnyOrder(inherited, otherQuiz);
    }

    @Test
    void quizDirectoryPaginatesTenAtATimeAndSortsByUpdatedTimeThenDescendingId() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        var newer = new ArrayList<Long>();
        var older = new ArrayList<Long>();
        for (int i = 0; i < 23; i++) {
            long quiz = createPublishableQuiz(manager, manager, 0);
            boolean recent = i % 2 == 0;
            jdbc.update("UPDATE quiz SET updated_at = ? WHERE id = ?",
                    recent ? LocalDateTime.of(2024, 3, 2, 9, 0) : LocalDateTime.of(2024, 3, 1, 9, 0), quiz);
            (recent ? newer : older).add(quiz);
        }
        var expected = new ArrayList<>(newer.reversed());
        expected.addAll(older.reversed());

        assertQuizDirectoryPage(token, null, 1, expected.subList(0, 10));
        assertQuizDirectoryPage(token, "2", 2, expected.subList(10, 20));
        assertQuizDirectoryPage(token, "3", 3, expected.subList(20, 23));
        assertQuizDirectoryPage(token, "4", 4, List.of());
        assertQuizDirectoryPage(token, "2147483647", Integer.MAX_VALUE, List.of());
    }

    @Test
    void quizDirectoryUsesTaipeiDateForAllStatusesAndIncludesBothOpeningBoundaries() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        ZoneId taipei = ZoneId.of("Asia/Taipei");
        Instant now = Instant.parse("2027-06-01T16:10:00Z");
        LocalDate taipeiDate = LocalDate.ofInstant(now, taipei);
        LocalDate utcDate = LocalDate.ofInstant(now, ZoneOffset.UTC);
        assertThat(taipeiDate).isNotEqualTo(utcDate);
        long draft = createPublishableQuiz(manager, manager, 0);
        long future = createPublishedQuiz(manager, manager, 1);
        long startsToday = createPublishedQuiz(manager, manager, 2);
        long endsToday = createPublishedQuiz(manager, manager, 3);
        long singleDay = createPublishedQuiz(manager, manager, 4);
        long ended = createPublishedQuiz(manager, manager, 5);
        setQuizDates(draft, taipeiDate.minusDays(2), taipeiDate.minusDays(1));
        setQuizDates(future, taipeiDate.plusDays(1), taipeiDate.plusDays(3));
        setQuizDates(startsToday, taipeiDate, taipeiDate.plusDays(1));
        setQuizDates(endsToday, taipeiDate.minusDays(1), taipeiDate);
        setQuizDates(singleDay, taipeiDate, taipeiDate);
        setQuizDates(ended, taipeiDate.minusDays(2), taipeiDate.minusDays(1));

        String response;
        try (var dates = mockStatic(LocalDate.class, CALLS_REAL_METHODS)) {
            dates.when(() -> LocalDate.now(taipei)).thenReturn(taipeiDate);
            dates.when(() -> LocalDate.now(ZoneOffset.UTC)).thenReturn(utcDate);
            dates.when(() -> LocalDate.now()).thenReturn(utcDate);
            response = content(quizDirectory(token, null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalItems").value(6)).andReturn());
        }

        var statuses = new HashMap<Long, String>();
        for (var item : json.readTree(response).get("data").get("items")) {
            long id = item.get("id").asLong();
            statuses.put(id, item.get("status").asText());
            if (id == singleDay) {
                assertThat(item.get("startDate").asText()).isEqualTo(taipeiDate.toString());
                assertThat(item.get("endDate").asText()).isEqualTo(taipeiDate.toString());
                assertThat(item.get("shareCode").asText()).isEqualTo(shareCode(singleDay));
                assertThat(item.get("version").asLong()).isEqualTo(4);
            }
        }
        assertThat(statuses).isEqualTo(Map.of(draft, "DRAFT", future, "NOT_STARTED", startsToday, "IN_PROGRESS",
                endsToday, "IN_PROGRESS", singleDay, "IN_PROGRESS", ended, "ENDED"));
    }

    @Test
    void quizDirectoryRejectsInvalidPagesAndReturnsAnEmptyListWhenThereAreNoQuizzes() throws Exception {
        String token = issue(createAccount("ADMIN"));
        for (String invalid : List.of("0", "-1", "text", "1.5", "2147483648")) {
            quizDirectory(token, invalid).andExpect(status().isBadRequest());
        }
        quizDirectory(token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    private void assertQuizDirectoryPage(String token, String requestedPage, int page, List<Long> expected)
            throws Exception {
        String response = content(quizDirectory(token, requestedPage).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(23))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(expected.size())).andReturn());
        assertThat(quizDirectoryIds(response)).containsExactlyElementsOf(expected);
    }

    private List<Long> quizDirectoryIds(String response) {
        var ids = new ArrayList<Long>();
        for (var item : json.readTree(response).get("data").get("items")) {
            ids.add(item.get("id").asLong());
        }
        return ids;
    }

    private ResultActions quizDirectory(String token, String page) throws Exception {
        var request = get(QUIZ_DIRECTORY_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (page != null) {
            request.queryParam("page", page);
        }
        return mvc.perform(request);
    }

    @Test
    void editQuizBasicsRequiresCurrentManagerOrSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        long quiz = createPublishableQuiz(creator, manager, 4);
        String token = issue(manager);
        String change = quizBasicsBody(UUID.randomUUID(), 4, Map.of("title", "更新標題"));

        mvc.perform(patch(DRAFT_PATH, quiz).contentType(MediaType.APPLICATION_JSON).content(change))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            editQuizBasics(issue(denied), quiz, change).andExpect(status().isForbidden());
        }
        editQuizBasics(token, Long.MAX_VALUE, change).andExpect(status().isNotFound());
        assertQuizBasicsEdits(quiz, 4, 0);

        editQuizBasics(token, quiz, change).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.title").value("更新標題"))
                .andExpect(jsonPath("$.data.description").value("測試說明"))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.version").value(5));
        editQuizBasics(issue(superAdmin), quiz, quizBasicsBody(UUID.randomUUID(), 5, Map.of("description", "新版說明")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.description").value("新版說明"))
                .andExpect(jsonPath("$.data.title").value("更新標題"))
                .andExpect(jsonPath("$.data.version").value(6));
        assertThat(jdbc.queryForObject("SELECT owner_account FROM quiz WHERE id = ?", String.class, quiz)).isEqualTo(manager);
        assertQuizBasicsEdits(quiz, 6, 2);
    }

    @Test
    void editQuizBasicsValidatesCombinedDatesTitleAndDescriptionBeforePersisting() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishableQuiz(manager, manager, 0);
        setQuizDates(quiz, LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 15));
        var before = jdbc.queryForMap("SELECT * FROM quiz WHERE id = ?", quiz);
        UUID operation = UUID.randomUUID();

        for (var invalid : List.of(
                Map.of("title", " \t "),
                Map.of("title", "🎯".repeat(201)),
                Map.of("description", " \n "),
                Map.of("description", "漢".repeat(21_846)),
                Map.of("endDate", "2027-01-09"),
                Map.of("startDate", "2027-01-16"),
                Map.of("startDate", "0999-12-31"),
                Map.of("endDate", "+10000-01-01"),
                Map.of("endDate", "invalid", "startDate", "2027-01-08"),
                Map.<String, String>of())) {
            editQuizBasics(token, quiz, quizBasicsBody(operation, 0, invalid)).andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForMap("SELECT * FROM quiz WHERE id = ?", quiz)).isEqualTo(before);
        assertQuizBasicsEdits(quiz, 0, 0);

        String title = "🎯".repeat(200);
        String description = "漢".repeat(21_845);
        editQuizBasics(token, quiz, quizBasicsBody(operation, 0, Map.of("title", title, "description", description,
                "startDate", "2027-01-20", "endDate", "2027-01-20"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value(title))
                .andExpect(jsonPath("$.data.description").value(description))
                .andExpect(jsonPath("$.data.startDate").value("2027-01-20"))
                .andExpect(jsonPath("$.data.endDate").value("2027-01-20"))
                .andExpect(jsonPath("$.data.version").value(1));
        assertThat(jdbc.queryForObject("SELECT OCTET_LENGTH(description) FROM quiz WHERE id = ?", Integer.class, quiz))
                .isEqualTo(65_535);
        assertQuizBasicsEdits(quiz, 1, 1);
    }

    @Test
    void editQuizBasicsReopensTheSamePublishedQuizAndRetainsExistingAnswers() throws Exception {
        String manager = createAccount("ADMIN");
        String managerToken = issue(manager);
        String existingToken = issue(createAccount("MEMBER"));
        String anotherToken = issue(createAccount("MEMBER"));
        long quiz = createPublishedQuiz(manager, manager, 5);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        LocalDate start = today.minusDays(2);
        setQuizDates(quiz, start, today);
        long question = seedQuestion(quiz, 2, "單選必填題", "SINGLE", true);
        long option = seedOption(question, 1, "既有選項");
        seedOption(question, 2, "第二個選項");
        String shareCode = shareCode(quiz);
        var answers = List.of(choiceAnswer(question, option));
        String receipt = content(submitAnswers(existingToken, shareCode, submissionBody(UUID.randomUUID(), 5, answers))
                .andExpect(status().isCreated()).andReturn());
        long existingSubmission = JsonPath.<Number>read(receipt, "$.data.submissionId").longValue();
        var initialSubmission = jdbc.queryForMap("SELECT * FROM quiz_submission WHERE id = ?", existingSubmission);
        var initialAnswers = jdbc.queryForList("SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id",
                existingSubmission);
        var initialOptions = storedOptions(question);

        editQuizBasics(managerToken, quiz, quizBasicsBody(UUID.randomUUID(), 5, Map.of("endDate", today.minusDays(1))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.published").value(true));
        readAnswerForm(anotherToken, shareCode).andExpect(status().isNotFound());
        submitAnswers(anotherToken, shareCode, submissionBody(UUID.randomUUID(), 6, answers))
                .andExpect(status().isNotFound());

        UUID reopen = UUID.randomUUID();
        String result = content(editQuizBasics(managerToken, quiz, quizBasicsBody(reopen, 6, Map.of("endDate", today)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.published").value(true))
                .andExpect(jsonPath("$.data.startDate").value(start.toString()))
                .andExpect(jsonPath("$.data.endDate").value(today.toString()))
                .andExpect(jsonPath("$.data.version").value(7)).andReturn());
        assertUtcTimes(quiz, manager, reopen, JsonPath.read(result, "$.data.updatedAt"));
        assertThat(shareCode(quiz)).isEqualTo(shareCode);
        assertThat(storedOptions(question)).isEqualTo(initialOptions);
        readAnswerForm(anotherToken, shareCode).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(7));
        submitAnswers(anotherToken, shareCode, submissionBody(UUID.randomUUID(), 6, answers))
                .andExpect(status().isConflict());
        submitAnswers(anotherToken, shareCode, submissionBody(UUID.randomUUID(), 7, answers))
                .andExpect(status().isCreated());
        readOwnSubmission(existingToken, shareCode).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(existingSubmission))
                .andExpect(jsonPath("$.data.answers[0].selectedOptionId").value(option));
        assertThat(jdbc.queryForMap("SELECT * FROM quiz_submission WHERE id = ?", existingSubmission))
                .isEqualTo(initialSubmission);
        assertThat(jdbc.queryForList("SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id", existingSubmission))
                .isEqualTo(initialAnswers);
        assertSubmissionState(quiz, 2, 2, 2);
        assertQuizBasicsEdits(quiz, 7, 2);
    }

    @Test
    void editQuizBasicsRejectsTrashAndStaleVersionsAndConcurrentReplaysIncrementOnlyOnce() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long quiz = createPublishableQuiz(manager, manager, 2);
        long trashed = createPublishableQuiz(manager, manager, 0);
        trashQuiz(token, trashed, UUID.randomUUID(), 0).andExpect(status().isOk());
        UUID operation = UUID.randomUUID();

        editQuizBasics(token, trashed, quizBasicsBody(operation, 1, Map.of("title", "垃圾桶修改")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("無法編輯垃圾桶中的問卷"));
        editQuizBasics(token, quiz, quizBasicsBody(operation, 1, Map.of("title", "舊版修改")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("問卷版本已變更，請重新載入"));
        assertQuizBasicsEdits(trashed, 1, 0);
        assertQuizBasicsEdits(quiz, 2, 0);

        String request = quizBasicsBody(operation, 2, Map.of("title", "新標題"));
        var results = race(() -> editQuizBasics(token, quiz, request), () -> editQuizBasics(token, quiz, request));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(200, 200);
        String first = content(results.getFirst());
        assertThat(json.readTree(content(results.getLast()))).isEqualTo(json.readTree(first));
        assertQuizBasicsEdits(quiz, 3, 1);

        editQuizBasics(token, quiz, quizBasicsBody(operation, 2, Map.of("title", "修改內容")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("此操作編號已用於其他請求"));
        editQuizBasics(token, quiz, quizBasicsBody(UUID.randomUUID(), 3, Map.of("description", "後續修改")))
                .andExpect(status().isOk());
        String retry = content(editQuizBasics(token, quiz, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(3)).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(json.readTree(first));
        readDraft(token, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(4))
                .andExpect(jsonPath("$.data.description").value("後續修改"));
        assertQuizBasicsEdits(quiz, 4, 2);
    }

    @Test
    void editQuizBasicsConcurrentManagerAndSuperAdminWithDifferentOperationsCommitOnlyOnce() throws Exception {
        String manager = createAccount("ADMIN");
        String managerToken = issue(manager);
        String superToken = issue(createAccount("SUPER_ADMIN"));
        long quiz = createPublishableQuiz(manager, manager, 4);
        String first = quizBasicsBody(UUID.randomUUID(), 4, Map.of("title", "管理者"));
        String second = quizBasicsBody(UUID.randomUUID(), 4, Map.of("title", "超級管理員"));

        var results = race(() -> editQuizBasics(managerToken, quiz, first), () -> editQuizBasics(superToken, quiz, second));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        String winningTitle = results.getFirst().getResponse().getStatus() == 200 ? "管理者" : "超級管理員";
        readDraft(managerToken, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value(winningTitle));
        assertQuizBasicsEdits(quiz, 5, 1);
    }

    private String quizBasicsBody(UUID operation, long version, Map<String, ?> fields) {
        var data = new HashMap<String, Object>(Map.of("operationId", operation, "version", version));
        data.putAll(fields);
        return json.writeValueAsString(data);
    }

    private ResultActions editQuizBasics(String token, long quiz, String request) throws Exception {
        return mvc.perform(patch(DRAFT_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    private void assertQuizBasicsEdits(long quiz, long version, int operations) {
        assertThat(jdbc.queryForObject("SELECT version FROM quiz WHERE id = ?", Long.class, quiz)).isEqualTo(version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE action = 'EDIT_BASICS' AND quiz_id = ?
                """, Integer.class, quiz)).isEqualTo(operations);
    }

    @Test
    void copyQuizAllowsOnlyTheCurrentManagerAndSuperAdmin() throws Exception {
        String creator = createAccount("ADMIN");
        String manager = createAccount("ADMIN");
        String outsider = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String superAdmin = createAccount("SUPER_ADMIN");
        String managerToken = issue(manager);
        long source = createQuiz(creator, manager, 4);
        UUID operation = UUID.randomUUID();

        mvc.perform(post(COPY_PATH, source).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("operationId", operation))))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of(creator, outsider, member)) {
            copyQuiz(issue(denied), source, operation).andExpect(status().isForbidden());
        }
        copyQuiz(managerToken, Long.MAX_VALUE, operation).andExpect(status().isNotFound());
        assertThat(copyOperations(operation)).isZero();

        long managerCopy = id(content(copyQuiz(managerToken, source, operation).andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.createdBy").value(manager))
                .andExpect(jsonPath("$.data.ownerAccount").value(manager)).andReturn()));
        readDraft(managerToken, managerCopy).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questions.length()").value(0));
        long adminCopy = id(content(copyQuiz(issue(superAdmin), source, operation).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.createdBy").value(superAdmin))
                .andExpect(jsonPath("$.data.ownerAccount").value(superAdmin)).andReturn()));
        assertThat(adminCopy).isNotEqualTo(managerCopy);
        assertThat(copyOperations(operation)).isEqualTo(2);

        jdbc.update("UPDATE quiz SET owner_account = ? WHERE id = ?", outsider, source);
        copyQuiz(managerToken, source, operation).andExpect(status().isForbidden());
        assertThat(copyOperations(operation)).isEqualTo(2);
    }

    @Test
    void copyQuizRejectsTrashWithoutCreatingADraftOrConsumingTheOperation() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long source = createPublishableQuiz(manager, manager, 7);
        long trash = createPublishableQuiz(manager, manager, 0);
        trashQuiz(token, trash, UUID.randomUUID(), 0).andExpect(status().isOk());
        UUID operation = UUID.randomUUID();

        copyQuiz(token, trash, operation).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("無法複製垃圾桶中的問卷"));
        copyQuiz(issue(createAccount("SUPER_ADMIN")), trash, operation).andExpect(status().isConflict());
        assertThat(copyOperations(operation)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz WHERE created_by = ?", Integer.class, manager))
                .isEqualTo(2);
        copyQuiz(token, source, operation).andExpect(status().isCreated());
        assertThat(copyOperations(operation)).isEqualTo(1);
    }

    @Test
    void copyQuizPreservesBasicsStructureAndRequiredFlagsWithNewIdsAndShareCode() throws Exception {
        String manager = createAccount("ADMIN");
        String managerToken = issue(manager);
        String memberToken = issue(createAccount("MEMBER"));
        long source = createQuiz(manager, manager, 7);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        setQuizDates(source, today.minusDays(1), today.plusDays(2));
        jdbc.update("UPDATE quiz SET title = ?, description = ? WHERE id = ?", "原問卷", "原說明\n第二行", source);
        long text = seedQuestion(source, 7, "文字題", "TEXT", true);
        long multi = seedQuestion(source, 3, "多選題", "MULTIPLE", false);
        long single = seedQuestion(source, 2, "單選題", "SINGLE", true);
        long multiLater = seedOption(multi, 5, "最後");
        long multiEarlier = seedOption(multi, 1, "最前");
        long chosen = seedOption(single, 2, "第一個有效編號");
        seedOption(single, 4, "另一個選項");
        publish(managerToken, source, UUID.randomUUID(), 7).andExpect(status().isOk());
        String sourceCode = shareCode(source);
        String receipt = content(submitAnswers(memberToken, sourceCode, submissionBody(UUID.randomUUID(), 8, List.of(
                textAnswer(text, "留在原卷"), choiceAnswer(multi, multiLater, multiEarlier), choiceAnswer(single, chosen))))
                .andExpect(status().isCreated()).andReturn());
        long submission = JsonPath.<Number>read(receipt, "$.data.submissionId").longValue();
        String quizSql = "SELECT * FROM quiz WHERE id = ?";
        String submissionSql = "SELECT * FROM quiz_submission WHERE id = ?";
        String answerSql = "SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id";
        var sourceBefore = jdbc.queryForMap(quizSql, source);
        var submissionBefore = jdbc.queryForMap(submissionSql, submission);
        var answersBefore = jdbc.queryForList(answerSql, submission);

        UUID operation = UUID.randomUUID();
        String response = content(copyQuiz(managerToken, source, operation).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sourceQuizId").value(source))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.version").value(0)).andReturn());
        long copy = id(response);
        String newCode = JsonPath.read(response, "$.data.shareCode");
        assertThat(copy).isNotEqualTo(source);
        assertThat(newCode).isNotEqualTo(sourceCode).isEqualTo(shareCode(copy));
        assertThat(UUID.fromString(newCode).toString()).isEqualTo(newCode);

        readDraft(managerToken, copy).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.title").value("原問卷"))
                .andExpect(jsonPath("$.data.description").value("原說明\n第二行"))
                .andExpect(jsonPath("$.data.startDate").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.data.endDate").value(today.plusDays(2).toString()))
                .andExpect(jsonPath("$.data.questionsEditable").value(true))
                .andExpect(jsonPath("$.data.questions.length()").value(3));
        String questionSql = "SELECT question_no, title, type, is_required FROM question WHERE quiz_id = ? ORDER BY question_no";
        assertThat(jdbc.queryForList(questionSql, copy)).isEqualTo(jdbc.queryForList(questionSql, source));
        String questionIdsSql = "SELECT id FROM question WHERE quiz_id = ? ORDER BY question_no";
        var sourceIds = jdbc.queryForList(questionIdsSql, Long.class, source);
        var copyIds = jdbc.queryForList(questionIdsSql, Long.class, copy);
        assertThat(copyIds).hasSize(3).doesNotContainAnyElementsOf(sourceIds);
        String optionsSql = "SELECT option_no, option_text FROM question_option WHERE question_id = ? ORDER BY option_no";
        String optionIdsSql = "SELECT id FROM question_option WHERE question_id = ? ORDER BY option_no";
        for (int i = 0; i < sourceIds.size(); i++) {
            assertThat(jdbc.queryForList(optionsSql, copyIds.get(i)))
                    .isEqualTo(jdbc.queryForList(optionsSql, sourceIds.get(i)));
            var originalOptionIds = jdbc.queryForList(optionIdsSql, Long.class, sourceIds.get(i));
            assertThat(jdbc.queryForList(optionIdsSql, Long.class, copyIds.get(i)))
                    .noneMatch(originalOptionIds::contains);
        }

        assertThat(jdbc.queryForMap(quizSql, source)).isEqualTo(sourceBefore);
        assertThat(jdbc.queryForMap(submissionSql, submission)).isEqualTo(submissionBefore);
        assertThat(jdbc.queryForList(answerSql, submission)).isEqualTo(answersBefore);
        assertSubmissionState(copy, 0, 0, 0);
        readOwnSubmission(memberToken, sourceCode).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionId").value(submission));
        readAnswerForm(memberToken, newCode).andExpect(status().isNotFound());
        assertUtcTimes(copy, manager, operation, JsonPath.read(response, "$.data.createdAt"));
    }

    @Test
    void copyQuizConcurrentRetriesWithTheSameOperationCreateOnlyOneDraft() throws Exception {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long source = createPublishableQuiz(manager, manager, 2);
        long other = createPublishedQuiz(manager, manager, 4);
        UUID operation = UUID.randomUUID();

        var results = race(() -> copyQuiz(token, source, operation), () -> copyQuiz(token, source, operation));
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactly(201, 201);
        String original = content(results.getFirst());
        assertThat(json.readTree(content(results.getLast()))).isEqualTo(json.readTree(original));
        copyQuiz(token, other, operation).andExpect(status().isConflict());
        publish(token, source, operation, 2).andExpect(status().isConflict());

        editQuizBasics(token, source, quizBasicsBody(UUID.randomUUID(), 2, Map.of("title", "原卷後續改名")))
                .andExpect(status().isOk());
        String retry = content(copyQuiz(token, source, operation).andExpect(status().isCreated()).andReturn());
        assertThat(json.readTree(retry)).isEqualTo(json.readTree(original));
        readDraft(token, id(retry)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("題目測試"))
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.questions.length()").value(1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz WHERE created_by = ?", Integer.class, manager))
                .isEqualTo(3);
        assertThat(copyOperations(operation)).isEqualTo(1);
    }

    @Test
    void copyQuizRollsBackDraftAndChildrenIfTheOperationWriteFails() {
        String manager = createAccount("ADMIN");
        String token = issue(manager);
        long source = createPublishableQuiz(manager, manager, 0);
        long question = seedQuestion(source, 2, "單選題", "SINGLE", true);
        seedOption(question, 1, "甲");
        seedOption(question, 2, "乙");
        UUID operation = UUID.randomUUID();
        var ids = new ArrayList<Long>();

        doAnswer(call -> {
            long draft = jdbc.queryForObject("SELECT id FROM quiz WHERE created_by = ? AND id <> ?", Long.class,
                    manager, source);
            ids.add(draft);
            assertQuestionAndOptionCounts(draft, 2, 2, 0);
            jdbc.update("""
                    INSERT INTO quiz_operation (user_account, operation_id, action, quiz_id, request_hash,
                        result_json, completed_at)
                    VALUES (?, ?, 'COPY', ?, UNHEX(REPEAT('00', 32)), '{}', UTC_TIMESTAMP(3))
                    """, "missing_" + UUID.randomUUID().toString().replace("-", ""), operation.toString(), draft);
            throw new AssertionError("Expected MySQL to reject a missing account reference");
        }).when(operationDao).save(any(QuizOperation.class));

        assertThatThrownBy(() -> copyQuiz(token, source, operation))
                .hasRootCauseInstanceOf(SQLException.class).hasStackTraceContaining("fk_quiz_operation_user");
        assertThat(ids).hasSize(1);
        long rolledBack = ids.getFirst();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM quiz WHERE id = ?", Integer.class, rolledBack)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question WHERE quiz_id = ?", Integer.class, rolledBack)).isZero();
        assertQuestionAndOptionCounts(source, 2, 2, 0);
        assertThat(copyOperations(operation)).isZero();
    }

    private ResultActions copyQuiz(String token, long quiz, UUID operation) throws Exception {
        return mvc.perform(post(COPY_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("operationId", operation))));
    }

    private int copyOperations(UUID operation) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE action = 'COPY' AND operation_id = ?
                """, Integer.class, operation.toString());
    }

    @Test
    void memberProfileRequiresAuthenticationAndOnlyUpdatesTheSignedInAccount() throws Exception {
        String account = createAccount("MEMBER");
        String other = createAccount("MEMBER");
        String suspended = createAccount("MEMBER");
        String unverified = createAccount("MEMBER");
        String suspendedToken = issue(suspended);
        String unverifiedToken = issue(unverified);
        jdbc.update("UPDATE quiz_user SET is_suspended = 1 WHERE account = ?", suspended);
        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", unverified);
        var changes = Map.of("account", other, "name", "  新姓名  ", "phone", " 0912345678 ",
                "birthDate", "1998-02-28", "email", "replacement@example.invalid", "role", "SUPER_ADMIN",
                "password", "changed", "authVersion", 123);
        var original = memberProfileRow(account);
        var otherBefore = memberProfileRow(other);

        mvc.perform(patch(PROFILE_PATH).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(changes)))
                .andExpect(status().isUnauthorized());
        for (String denied : List.of("invalid", suspendedToken, unverifiedToken)) {
            updateMemberProfile(denied, changes).andExpect(status().isUnauthorized());
        }
        assertThat(memberProfileRow(account)).isEqualTo(original);
        assertThat(memberProfileRow(other)).isEqualTo(otherBefore);

        String response = content(updateMemberProfile(issue(account), changes).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.account").value(account))
                .andExpect(jsonPath("$.data.name").value("新姓名"))
                .andExpect(jsonPath("$.data.phone").value("0912345678"))
                .andExpect(jsonPath("$.data.birthDate").value("1998-02-28"))
                .andExpect(jsonPath("$.data.email").doesNotExist()).andReturn());

        var updated = memberProfileRow(account);
        assertThat(updated).containsEntry("name", "新姓名").containsEntry("phone", "0912345678")
                .containsEntry("birth_date", "1998-02-28");
        for (String field : List.of("email", "role", "password", "auth_version", "is_verified", "is_suspended", "created_at")) {
            assertThat(updated).containsEntry(field, original.get(field));
        }
        var persisted = LocalDateTime.parse((String) updated.get("updated_at")).toInstant(ZoneOffset.UTC);
        assertThat(persisted).isEqualTo(Instant.parse(JsonPath.read(response, "$.data.updatedAt")));
        assertThat(memberProfileRow(other)).isEqualTo(otherBefore);
    }

    @Test
    void memberProfileValidatesNamesPhoneAndTaipeiBirthDatesWithoutPartialWrites() throws Exception {
        String account = createAccount("MEMBER");
        String token = issue(account);
        var original = memberProfileRow(account);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        for (var invalid : List.of(
                Map.of("name", " \t "),
                Map.of("name", "名".repeat(101)),
                Map.of("phone", "0812345678", "name", "不應寫入"),
                Map.of("phone", "091234567", "name", "不應寫入"),
                Map.of("phone", "09１２３４５６７８"),
                Map.of("birthDate", today.plusDays(1).toString(), "name", "不應寫入"),
                Map.of("birthDate", "0999-12-31"),
                Map.of("birthDate", "2000-02-30"),
                Map.of("email", "replacement@example.invalid"),
                Map.<String, String>of())) {
            updateMemberProfile(token, invalid).andExpect(status().isBadRequest());
        }
        assertThat(memberProfileRow(account)).isEqualTo(original);

        updateMemberProfile(token, Map.of("name", "名".repeat(100), "birthDate", today.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("名".repeat(100)))
                .andExpect(jsonPath("$.data.birthDate").value(today.toString()))
                .andExpect(jsonPath("$.data.phone").value(original.get("phone")));
    }

    @Test
    void memberProfileAllowsPartialUpdatesForAllActiveRolesAndKeepsTheCurrentJwtValid() throws Exception {
        for (String role : List.of("MEMBER", "ADMIN", "SUPER_ADMIN")) {
            String account = createAccount(role);
            String token = issue(account);
            var changes = new HashMap<String, Object>();
            changes.put("name", null);
            changes.put("phone", "0987654321");
            updateMemberProfile(token, changes).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.account").value(account))
                    .andExpect(jsonPath("$.data.name").value("題目測試"))
                    .andExpect(jsonPath("$.data.phone").value("0987654321"))
                    .andExpect(jsonPath("$.data.birthDate").value("2000-01-01"));

            mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.account").value(account))
                    .andExpect(jsonPath("$.data.role").value(role));
        }
    }

    @Test
    void memberProfilePreservesExistingSnapshotsAndUsesUpdatedValuesForNewSubmissions() throws Exception {
        String manager = createAccount("ADMIN");
        String member = createAccount("MEMBER");
        String token = issue(member);
        String managerToken = issue(manager);
        long originalQuiz = createPublishedQuiz(manager, manager, 1);
        long nextQuiz = createPublishedQuiz(manager, manager, 2);
        long originalQuestion = seedQuestion(originalQuiz, 2, "必填文字題", "TEXT", true);
        long nextQuestion = seedQuestion(nextQuiz, 2, "第二份問卷文字題", "TEXT", true);
        String firstReceipt = content(submitAnswers(token, shareCode(originalQuiz),
                submissionBody(UUID.randomUUID(), 1, List.of(textAnswer(originalQuestion, "既有回覆"))))
                .andExpect(status().isCreated()).andReturn());
        long first = JsonPath.<Number>read(firstReceipt, "$.data.submissionId").longValue();
        var before = jdbc.queryForMap("SELECT * FROM quiz_submission WHERE id = ?", first);
        var answersBefore = jdbc.queryForList("SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id", first);
        LocalDate newBirthday = LocalDate.of(1990, 8, 1);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        int expectedOldAge = Period.between(LocalDate.of(2000, 1, 1), today).getYears();
        int expectedNewAge = Period.between(newBirthday, today).getYears();

        updateMemberProfile(token, Map.of("name", "更新後姓名", "phone", "0923456789", "birthDate", newBirthday.toString()))
                .andExpect(status().isOk());
        String secondReceipt = content(submitAnswers(token, shareCode(nextQuiz),
                submissionBody(UUID.randomUUID(), 2, List.of(textAnswer(nextQuestion, "新問卷回覆"))))
                .andExpect(status().isCreated()).andReturn());
        long second = JsonPath.<Number>read(secondReceipt, "$.data.submissionId").longValue();

        assertThat(jdbc.queryForMap("SELECT * FROM quiz_submission WHERE id = ?", first)).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM quiz_answer_detail WHERE submission_id = ? ORDER BY id", first))
                .isEqualTo(answersBefore);
        submissionDetail(managerToken, originalQuiz, first).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.snapshot.name").value("題目測試"))
                .andExpect(jsonPath("$.data.snapshot.phone").value("0900000000"))
                .andExpect(jsonPath("$.data.snapshot.email").value(member + "@example.invalid"))
                .andExpect(jsonPath("$.data.snapshot.age").value(expectedOldAge));
        submissionDetail(managerToken, nextQuiz, second).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.snapshot.name").value("更新後姓名"))
                .andExpect(jsonPath("$.data.snapshot.phone").value("0923456789"))
                .andExpect(jsonPath("$.data.snapshot.email").value(member + "@example.invalid"))
                .andExpect(jsonPath("$.data.snapshot.age").value(expectedNewAge));
    }

    private Map<String, Object> memberProfileRow(String account) {
        return jdbc.queryForMap("""
                SELECT name, phone, DATE_FORMAT(birth_date, '%Y-%m-%d') AS birth_date, email, role, password,
                       auth_version, is_verified, is_suspended, created_at,
                       DATE_FORMAT(updated_at, '%Y-%m-%dT%H:%i:%s.%f') AS updated_at
                FROM quiz_user WHERE account = ?
                """, account);
    }

    private ResultActions updateMemberProfile(String token, Map<String, ?> changes) throws Exception {
        return mvc.perform(patch(PROFILE_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(changes)));
    }

    private ResultActions reorder(String token, long quiz, String request) throws Exception {
        return mvc.perform(put(REORDER_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    private String reorderBody(UUID operation, long version, List<Long> questionIds) {
        return json.writeValueAsString(Map.of("operationId", operation, "version", version, "questionIds", questionIds));
    }

    private void assertReorderState(long quiz, int questions, int options, long version, int operations) {
        assertQuestionAndOptionCounts(quiz, questions, options, version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'REORDER_QUESTIONS'
                """, Integer.class, quiz)).isEqualTo(operations);
    }

    private ResultActions deleteQuestion(String token, long quiz, long question, UUID operation, long version)
            throws Exception {
        return mvc.perform(delete(EDIT_PATH, quiz, question).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .param("operationId", operation.toString()).param("version", Long.toString(version)));
    }

    private void assertDeleteState(long quiz, int questionCount, int optionCount, long version, int deletionCount) {
        assertQuestionAndOptionCounts(quiz, questionCount, optionCount, version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'DELETE_QUESTION'
                """, Integer.class, quiz)).isEqualTo(deletionCount);
    }

    private ResultActions edit(String token, long quiz, long question, String request) throws Exception {
        return mvc.perform(put(EDIT_PATH, quiz, question).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    private void assertQuestion(long question, String title, String type, int number, boolean required) {
        var stored = jdbc.queryForObject("""
                SELECT title, type, question_no, is_required FROM question WHERE id = ?
                """, (row, index) -> new StoredQuestion(question, row.getString("title"), row.getString("type"),
                row.getInt("question_no"), row.getBoolean("is_required")), question);
        assertThat(stored).isEqualTo(new StoredQuestion(question, title, type, number, required));
    }

    private void assertEditState(long quiz, int questionCount, int optionCount, long version, int editCount) {
        assertQuestionAndOptionCounts(quiz, questionCount, optionCount, version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'EDIT_QUESTION'
                """, Integer.class, quiz)).isEqualTo(editCount);
    }

    private ResultActions readDraft(String token, long quiz) throws Exception {
        return mvc.perform(get(DRAFT_PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private long seedQuestion(long quiz, int number, String title, String type, boolean required) {
        jdbc.update("INSERT INTO question (quiz_id, question_no, title, type, is_required) VALUES (?, ?, ?, ?, ?)",
                quiz, number, title, type, required);
        return jdbc.queryForObject("SELECT id FROM question WHERE quiz_id = ? AND question_no = ?",
                Long.class, quiz, number);
    }

    private long seedOption(long question, int number, String text) {
        jdbc.update("INSERT INTO question_option (question_id, option_no, option_text) VALUES (?, ?, ?)",
                question, number, text);
        return jdbc.queryForObject("SELECT id FROM question_option WHERE question_id = ? AND option_no = ?",
                Long.class, question, number);
    }

    private void assertOptions(String response, List<String> expected) {
        List<Number> returnedIds = JsonPath.read(response, "$.data.options[*].id");
        var stored = storedOptions(id(response));
        assertThat(returnedIds).hasSize(expected.size());
        var expectedOptions = IntStream.range(0, expected.size())
                .mapToObj(index -> new StoredOption(returnedIds.get(index).longValue(), index + 1, expected.get(index)))
                .toList();
        assertThat(stored).containsExactlyElementsOf(expectedOptions);
    }

    private List<StoredOption> storedOptions(long questionId) {
        return jdbc.query("""
                SELECT id, option_no, option_text FROM question_option WHERE question_id = ? ORDER BY option_no
                """, (row, index) -> new StoredOption(row.getLong("id"), row.getInt("option_no"),
                row.getString("option_text")), questionId);
    }

    private void assertUtcTimes(long quiz, String account, UUID operation, String timestamp) {
        var expected = LocalDateTime.ofInstant(Instant.parse(timestamp), ZoneOffset.UTC);
        var actual = jdbc.queryForObject("""
                SELECT DATE_FORMAT(q.updated_at, '%Y-%m-%dT%H:%i:%s.%f'),
                       DATE_FORMAT(o.completed_at, '%Y-%m-%dT%H:%i:%s.%f')
                FROM quiz q JOIN quiz_operation o ON o.quiz_id = q.id
                WHERE q.id = ? AND o.user_account = ? AND o.operation_id = ?
                """, (row, index) -> List.of(LocalDateTime.parse(row.getString(1)),
                LocalDateTime.parse(row.getString(2))), quiz, account, operation.toString());
        assertThat(actual).containsExactly(expected, expected);
    }

    private static List<MvcResult> race(Callable<ResultActions> first, Callable<ResultActions> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(simultaneous(barrier, first));
            var b = executor.submit(simultaneous(barrier, second));
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        }
    }

    private static Callable<MvcResult> simultaneous(CyclicBarrier barrier, Callable<ResultActions> action) {
        return () -> {
            barrier.await(10, TimeUnit.SECONDS);
            return action.call().andReturn();
        };
    }

    private ResultActions add(String token, long quiz, String request) throws Exception {
        return mvc.perform(post(PATH, quiz).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request));
    }

    private String body(UUID operation, long version, String type, String title, List<String> choices) {
        return body(operation, version, type, title, choices, false);
    }

    private String body(UUID operation, long version, String type, String title, List<String> choices, Boolean required) {
        Map<String, Object> fields = new HashMap<>(Map.of("operationId", operation, "version", version,
                "type", type, "title", title));
        if (choices != null) {
            fields.put("options", choices);
        }
        if (required != null) {
            fields.put("required", required);
        }
        return json.writeValueAsString(fields);
    }

    private static String content(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static long id(String response) {
        Number id = JsonPath.read(response, "$.data.id");
        return id.longValue();
    }

    private String createAccount(String role) {
        String account = "quizq_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '題目測試', '0900000000', ?, '2000-01-01', ?, 1, 0, 0,
                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid", role);
        fixtureAccounts.add(account);
        return account;
    }

    private String issue(String account) {
        return jwtIssuer.issue(new AuthenticatedUser(account, "MEMBER", 0)).value();
    }

    private long createQuiz(String creator, String owner, long version) {
        String code = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO quiz (title, description, start_date, end_date, created_by, owner_account,
                    share_code, version, created_at, updated_at)
                VALUES ('題目測試', '測試說明', '2027-01-03', '2027-01-03', ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, creator, owner, code, version);
        return jdbc.queryForObject("SELECT id FROM quiz WHERE share_code = ?", Long.class, code);
    }

    private long createQuizThroughApi(String token) throws Exception {
        String request = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "title", "題目測試",
                "description", "測試說明", "startDate", "2027-01-03", "endDate", "2027-01-03"));
        return id(content(mvc.perform(post("/api/admin/quizzes").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isCreated()).andReturn()));
    }

    private void assertCounts(long quiz, int questionCount, int optionCount, long version, int operationCount) {
        assertQuestionAndOptionCounts(quiz, questionCount, optionCount, version);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'ADD_QUESTION'
                """, Integer.class, quiz)).isEqualTo(operationCount);
    }

    private void assertQuestionAndOptionCounts(long quiz, int questionCount, int optionCount, long version) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question WHERE quiz_id = ?", Integer.class, quiz))
                .isEqualTo(questionCount);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM question_option o JOIN question q ON q.id = o.question_id WHERE q.quiz_id = ?
                """, Integer.class, quiz)).isEqualTo(optionCount);
        assertThat(jdbc.queryForObject("SELECT version FROM quiz WHERE id = ?", Long.class, quiz)).isEqualTo(version);
    }

    private record StoredQuestion(long id, String title, String type, int number, boolean required) {
    }

    private record StoredOption(long id, int number, String text) {
    }
}
