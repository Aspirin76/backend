package tw.edu.survey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.SQLIntegrityConstraintViolationException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizOperationDao;
import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class QuizTrashCleanupMysqlTest {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private QuizDao quizzes;
    @MockitoSpyBean
    private QuizPurgeService purge;
    @MockitoSpyBean
    private QuizOperationDao operations;

    @MockitoSpyBean
    private QuizQuestionService questions;
    @Autowired
    private JwtIssuer jwtIssuer;
    @Autowired
    private WebApplicationContext webContext;
    @Autowired
    private FilterChainProxy securityFilterChain;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    private final List<String> accounts = new ArrayList<>();
    private final List<Long> quizIds = new ArrayList<>();

    @AfterEach
    void removeFixtures() {
        for (long quiz : quizIds) {
            jdbc.update("DELETE FROM quiz_purge_receipt WHERE quiz_id = ?", quiz);
            jdbc.update("DELETE FROM quiz_operation WHERE quiz_id = ?", quiz);
            jdbc.update("DELETE FROM quiz_submission WHERE quiz_id = ?", quiz);
            jdbc.update("DELETE FROM quiz WHERE id = ?", quiz);
        }
        for (String account : accounts) {
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        }
    }

    @Test
    void selectsAndPurgesAtTheExactThirtyDayBoundaryAndRechecksTrashedState() {
        String owner = seedAccount();
        LocalDateTime runAt = LocalDateTime.of(2027, 1, 15, 19, 0);
        LocalDateTime cutoff = runAt.minusDays(30);
        long exact = seedQuiz(owner, cutoff);
        long newer = seedQuiz(owner, cutoff.plusNanos(1_000_000));
        long older = seedQuiz(owner, cutoff.minusNanos(1_000_000));
        long restored = seedQuiz(owner, cutoff.minusDays(1));

        assertThat(quizzes.findExpiredTrashIds(cutoff, exact - 1, PageRequest.of(0, 100)))
                .contains(exact, older, restored).doesNotContain(newer);
        jdbc.update("UPDATE quiz SET deleted_at = NULL, deleted_by = NULL WHERE id = ?", restored);

        assertThat(purge.purgeExpired(newer, cutoff)).isFalse();
        assertThat(purge.purgeExpired(restored, cutoff)).isFalse();
        assertThat(purge.purgeExpired(exact, cutoff)).isTrue();
        assertThat(purge.purgeExpired(older, cutoff)).isTrue();
        assertThat(quizzes.existsById(exact)).isFalse();
        assertThat(quizzes.existsById(older)).isFalse();
        for (long removed : List.of(exact, older)) {
            assertThat(jdbc.queryForObject("SELECT trigger_source FROM quiz_purge_receipt WHERE quiz_id = ?",
                    String.class, removed)).isEqualTo("SCHEDULED");
        }
        for (long kept : List.of(newer, restored)) {
            assertThat(count("SELECT COUNT(*) FROM quiz_purge_receipt WHERE quiz_id = ?", kept)).isZero();
        }
        assertThat(quizzes.existsById(newer)).isTrue();
        assertThat(quizzes.existsById(restored)).isTrue();
    }

    @Test
    void rollsBackFailedQuizContinuesToTheNextAndRetriesOnTheNextSweep() {
        String owner = seedAccount();
        String respondent = seedAccount();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        long failed = seedQuiz(owner, now.minusDays(31));
        long next = seedQuiz(owner, now.minusDays(32));
        long newer = seedQuiz(owner, now.minusDays(29));
        var failedData = seedResponse(failed, respondent);
        var nextData = seedResponse(next, respondent);
        String operation = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO quiz_operation (user_account, operation_id, action, quiz_id, request_hash,
                    result_json, completed_at)
                VALUES (?, ?, 'TRASH', ?, UNHEX(REPEAT('31', 32)), '{}', UTC_TIMESTAMP(3))
                """, owner, operation, failed);
        var quizBefore = jdbc.queryForMap("SELECT * FROM quiz WHERE id = ?", failed);
        var answersBefore = jdbc.queryForMap("SELECT * FROM quiz_answer_detail WHERE submission_id = ?",
                failedData.submissionId());

        doAnswer(call -> {
            assertPurged(failed, failedData);
            jdbc.update("DELETE FROM quiz_operation WHERE quiz_id = ?", failed);
            jdbc.update("""
                    INSERT INTO quiz_operation (user_account, operation_id, action, quiz_id, request_hash,
                        result_json, completed_at)
                    VALUES (?, ?, 'TRASH', ?, UNHEX(REPEAT('00', 32)), '{}', UTC_TIMESTAMP(3))
                    """, "missing_" + UUID.randomUUID().toString().replace("-", ""), operation, failed);
            throw new AssertionError("Expected MySQL to reject a missing account reference");
        }).when(operations).deleteForQuizPurge(failed);

        var scopedScan = mock(QuizDao.class);
        when(scopedScan.findExpiredTrashIds(any(), anyLong(), any(Pageable.class))).thenAnswer(call -> {
            LocalDateTime cutoff = call.getArgument(0);
            long cursor = call.getArgument(1);
            Pageable page = call.getArgument(2);
            return quizzes.findExpiredTrashIds(cutoff, Math.max(cursor, failed - 1), page).stream()
                    .filter(id -> id == failed || id == next || id == newer).toList();
        });
        var cleanup = new QuizTrashCleanup(scopedScan, purge);
        cleanup.cleanExpired();

        assertThat(jdbc.queryForMap("SELECT * FROM quiz WHERE id = ?", failed)).isEqualTo(quizBefore);
        assertThat(jdbc.queryForMap("SELECT * FROM quiz_answer_detail WHERE submission_id = ?", failedData.submissionId()))
                .isEqualTo(answersBefore);
        assertThat(count("SELECT COUNT(*) FROM quiz_submission WHERE id = ?", failedData.submissionId())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM question WHERE id = ?", failedData.questionId())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM question_option WHERE id = ?", failedData.optionId())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ?", failed)).isEqualTo(1);
        assertPurged(next, nextData);
        assertThat(quizzes.existsById(newer)).isTrue();

        reset(operations);
        cleanup.cleanExpired();

        assertPurged(failed, failedData);
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ?", failed)).isZero();
        assertThat(quizzes.existsById(newer)).isTrue();
    }

    @Test
    void cleanupSkipsItsSelectedQuizWhenRestoreCommitsJustBeforeTheCutoff() throws Exception {
        String owner = seedAccount();
        LocalDateTime sweepAt = currentSweepTime();
        long quiz = seedQuiz(owner, sweepAt.minusDays(30));
        String shareCode = jdbc.queryForObject("SELECT share_code FROM quiz WHERE id = ?", String.class, quiz);
        var response = seedResponse(quiz, seedAccount());
        String token = managerToken(owner);
        UUID operation = UUID.randomUUID();
        var selected = new CountDownLatch(1);
        var finishRestore = new CountDownLatch(1);
        var cleanup = cleanupForQuiz(quiz, () -> {
            selected.countDown();
            await(finishRestore);
        });

        try (var executor = Executors.newSingleThreadExecutor()) {
            var cleanupRun = executor.submit(() -> runAt(cleanup, sweepAt));
            try {
                await(selected);
                restoreAt(token, quiz, operation, sweepAt.minusNanos(1_000_000))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(2))
                        .andExpect(jsonPath("$.data.published").value(false))
                        .andExpect(jsonPath("$.data.shareCode").value(shareCode));
            } finally {
                finishRestore.countDown();
            }
            cleanupRun.get(10, TimeUnit.SECONDS);
        }

        assertThat(jdbc.queryForMap("SELECT deleted_at, deleted_by, version, is_published FROM quiz WHERE id = ?", quiz))
                .containsEntry("deleted_at", null).containsEntry("deleted_by", null)
                .containsEntry("version", 2L).containsEntry("is_published", false);
        assertThat(count("SELECT COUNT(*) FROM question WHERE id = ?", response.questionId())).isOne();
        assertThat(count("SELECT COUNT(*) FROM question_option WHERE id = ?", response.optionId())).isOne();
        assertThat(count("SELECT COUNT(*) FROM quiz_submission WHERE id = ?", response.submissionId())).isOne();
        assertThat(count("SELECT COUNT(*) FROM quiz_answer_detail WHERE submission_id = ?", response.submissionId()))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'RESTORE'", quiz)).isOne();
    }

    @Test
    void restoreRejectsTheExactCutoffWhileCleanupDeletesTheQuiz() throws Exception {
        String owner = seedAccount();
        LocalDateTime sweepAt = currentSweepTime();
        long quiz = seedQuiz(owner, sweepAt.minusDays(30));
        var response = seedResponse(quiz, seedAccount());
        String token = managerToken(owner);
        var selected = new CountDownLatch(1);
        var finishRestore = new CountDownLatch(1);
        var cleanup = cleanupForQuiz(quiz, () -> {
            selected.countDown();
            await(finishRestore);
        });

        try (var executor = Executors.newSingleThreadExecutor()) {
            var cleanupRun = executor.submit(() -> runAt(cleanup, sweepAt));
            try {
                await(selected);
                restoreAt(token, quiz, UUID.randomUUID(), sweepAt)
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.message").value("僅能還原移入垃圾桶未滿 30 天的問卷"));
            } finally {
                finishRestore.countDown();
            }
            cleanupRun.get(10, TimeUnit.SECONDS);
        }

        assertPurged(quiz, response);
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ?", quiz)).isZero();
    }

    @Test
    void restoreWaitsForTheInFlightDeletionThenReportsThatTheQuizIsGone() throws Exception {
        String owner = seedAccount();
        LocalDateTime sweepAt = currentSweepTime();
        long quiz = seedQuiz(owner, sweepAt.minusDays(30));
        var response = seedResponse(quiz, seedAccount());
        String token = managerToken(owner);
        UUID operation = UUID.randomUUID();
        var purgeHasLocks = new CountDownLatch(1);
        var allowPurge = new CountDownLatch(1);
        var restoreEntered = new CountDownLatch(1);

        doAnswer(call -> {
            purgeHasLocks.countDown();
            await(allowPurge);
            return call.callRealMethod();
        }).when(AopTestUtils.<QuizPurgeService>getUltimateTargetObject(purge)).deleteLockedQuiz(quiz, 1);
        doAnswer(call -> {
            restoreEntered.countDown();
            return call.callRealMethod();
        }).when(AopTestUtils.<QuizQuestionService>getUltimateTargetObject(questions)).restoreFromTrash(owner, quiz, operation, 1);

        var cleanup = cleanupForQuiz(quiz, () -> {});
        try (var executor = Executors.newFixedThreadPool(2)) {
            var cleanupRun = executor.submit(() -> runAt(cleanup, sweepAt));
            try {
                await(purgeHasLocks);
                var restoreRun = executor.submit(() -> restoreAt(token, quiz, operation, sweepAt));
                await(restoreEntered);
                assertThatThrownBy(() -> restoreRun.get(150, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                allowPurge.countDown();
                restoreRun.get(10, TimeUnit.SECONDS).andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.message").value("找不到問卷"));
            } finally {
                allowPurge.countDown();
            }
            cleanupRun.get(10, TimeUnit.SECONDS);
        }

        assertPurged(quiz, response);
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ?", quiz)).isZero();
    }

    @Test
    void manualPurgeWinsAfterTheSchedulerHasSelectedTheSameQuizAndReplaysTheOriginalReceipt() throws Exception {
        String owner = seedAccount();
        LocalDateTime sweepAt = currentSweepTime();
        long quiz = seedQuiz(owner, sweepAt.minusDays(30));
        var response = seedResponse(quiz, seedAccount());
        String token = managerToken(owner);
        UUID operation = UUID.randomUUID();
        var selected = new CountDownLatch(1);
        var finishManual = new CountDownLatch(1);
        var cleanup = cleanupForQuiz(quiz, () -> {
            selected.countDown();
            await(finishManual);
        });

        String firstReceipt;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var cleanupRun = executor.submit(() -> runAt(cleanup, sweepAt));
            try {
                await(selected);
                firstReceipt = manualPurge(token, quiz, operation).andExpect(status().isOk()).andReturn()
                        .getResponse().getContentAsString();
            } finally {
                finishManual.countDown();
            }
            cleanupRun.get(10, TimeUnit.SECONDS);
        }

        String replay = manualPurge(token, quiz, operation).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(replay).isEqualTo(firstReceipt);
        assertPurged(quiz, response);
        assertReceiptSource(quiz, "MANUAL");
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'PURGE'", quiz)).isOne();
    }

    @Test
    void scheduledPurgeWinsAgainstAnInFlightManualRequestAndDoesNotWriteAManualReceipt() throws Exception {
        String owner = seedAccount();
        LocalDateTime sweepAt = currentSweepTime();
        long quiz = seedQuiz(owner, sweepAt.minusDays(30));
        var response = seedResponse(quiz, seedAccount());
        String token = managerToken(owner);
        UUID operation = UUID.randomUUID();
        var scheduledHasLocks = new CountDownLatch(1);
        var allowScheduled = new CountDownLatch(1);
        var manualEntered = new CountDownLatch(1);

        doAnswer(call -> {
            scheduledHasLocks.countDown();
            await(allowScheduled);
            return call.callRealMethod();
        }).when(AopTestUtils.<QuizPurgeService>getUltimateTargetObject(purge)).deleteLockedQuiz(quiz, 1);
        doAnswer(call -> {
            manualEntered.countDown();
            return call.callRealMethod();
        }).when(AopTestUtils.<QuizQuestionService>getUltimateTargetObject(questions))
                .purgeFromTrash(owner, quiz, operation, 1, "清理測試");

        var cleanup = cleanupForQuiz(quiz, () -> {});
        try (var executor = Executors.newFixedThreadPool(2)) {
            var cleanupRun = executor.submit(() -> runAt(cleanup, sweepAt));
            try {
                await(scheduledHasLocks);
                var manualRun = executor.submit(() -> manualPurge(token, quiz, operation));
                await(manualEntered);
                assertThatThrownBy(() -> manualRun.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                allowScheduled.countDown();
                manualRun.get(10, TimeUnit.SECONDS).andExpect(status().isNotFound());
            } finally {
                allowScheduled.countDown();
            }
            cleanupRun.get(10, TimeUnit.SECONDS);
        }

        assertPurged(quiz, response);
        assertReceiptSource(quiz, "SCHEDULED");
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ?", quiz)).isZero();
        manualPurge(token, quiz, operation).andExpect(status().isNotFound());
    }

    @Test
    void failureToInsertTheDedicatedReceiptRollsBackManualAndScheduledPurge() throws Exception {
        String owner = seedAccount();
        LocalDateTime sweepAt = currentSweepTime();
        long quiz = seedQuiz(owner, sweepAt.minusDays(30));
        var response = seedResponse(quiz, seedAccount());
        String token = managerToken(owner);
        UUID operation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO quiz_operation (user_account, operation_id, action, quiz_id, request_hash,
                    result_json, completed_at)
                VALUES (?, ?, 'TRASH', ?, UNHEX(REPEAT('31', 32)), '{}', UTC_TIMESTAMP(3))
                """, owner, UUID.randomUUID().toString(), quiz);
        jdbc.update("""
                INSERT INTO quiz_purge_receipt (quiz_id, purged_at, trigger_source)
                VALUES (?, UTC_TIMESTAMP(3), 'SCHEDULED')
                """, quiz);

        String mainSql = "SELECT * FROM quiz WHERE id = ?";
        String answerSql = "SELECT * FROM quiz_answer_detail WHERE submission_id = ?";
        var quizBefore = jdbc.queryForMap(mainSql, quiz);
        var answerBefore = jdbc.queryForMap(answerSql, response.submissionId());

        assertThatThrownBy(() -> manualPurge(token, quiz, operation))
                .hasRootCauseInstanceOf(SQLIntegrityConstraintViolationException.class);
        assertThatThrownBy(() -> purge.purgeExpired(quiz, sweepAt.minusDays(30)))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(jdbc.queryForMap(mainSql, quiz)).isEqualTo(quizBefore);
        assertThat(jdbc.queryForMap(answerSql, response.submissionId())).isEqualTo(answerBefore);
        assertThat(count("SELECT COUNT(*) FROM question WHERE id = ?", response.questionId())).isOne();
        assertThat(count("SELECT COUNT(*) FROM question_option WHERE id = ?", response.optionId())).isOne();
        assertThat(count("SELECT COUNT(*) FROM quiz_submission WHERE id = ?", response.submissionId())).isOne();
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'TRASH'", quiz)).isOne();
        assertThat(count("SELECT COUNT(*) FROM quiz_operation WHERE quiz_id = ? AND action = 'PURGE'", quiz)).isZero();
        assertReceiptSource(quiz, "SCHEDULED");

        jdbc.update("DELETE FROM quiz_purge_receipt WHERE quiz_id = ?", quiz);
        manualPurge(token, quiz, operation).andExpect(status().isOk());
        assertPurged(quiz, response);
        assertReceiptSource(quiz, "MANUAL");
    }

    private ResultActions manualPurge(String token, long quiz, UUID operation) throws Exception {
        return mvc.perform(post("/api/admin/quizzes/{id}/purge", quiz)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"operationId":"%s","version":1,"confirmTitle":"清理測試"}
                        """.formatted(operation)));
    }

    private void assertReceiptSource(long quiz, String expectedSource) {
        assertThat(jdbc.queryForList("SELECT trigger_source FROM quiz_purge_receipt WHERE quiz_id = ?",
                String.class, quiz)).containsExactly(expectedSource);
    }

    private static LocalDateTime currentSweepTime() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }

    private QuizTrashCleanup cleanupForQuiz(long quiz, Runnable afterSelection) {
        // Use the real eligibility query while preventing this test from deleting other quizzes.
        var scopedScan = mock(QuizDao.class);
        when(scopedScan.findExpiredTrashIds(any(), anyLong(), any(Pageable.class))).thenAnswer(call -> {
            LocalDateTime cutoff = call.getArgument(0);
            long cursor = call.getArgument(1);
            Pageable page = call.getArgument(2);
            var matches = quizzes.findExpiredTrashIds(cutoff, Math.max(cursor, quiz - 1), page).stream()
                    .filter(id -> id == quiz).toList();
            if (!matches.isEmpty()) {
                afterSelection.run();
            }
            return matches;
        });
        return new QuizTrashCleanup(scopedScan, purge);
    }

    private static void runAt(QuizTrashCleanup cleanup, LocalDateTime timestamp) {
        try (var times = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS)) {
            times.when(() -> LocalDateTime.now(ZoneOffset.UTC)).thenReturn(timestamp);
            cleanup.cleanExpired();
        }
    }

    private String managerToken(String owner) {
        return jwtIssuer.issue(new AuthenticatedUser(owner, "ADMIN", 0)).value();
    }

    private ResultActions restoreAt(String token, long quiz, UUID operation, LocalDateTime timestamp) throws Exception {
        Instant now = timestamp.toInstant(ZoneOffset.UTC);
        try (var times = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            times.when(Instant::now).thenReturn(now);
            return mvc.perform(post("/api/admin/quizzes/{id}/restore", quiz)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"operationId":"%s","version":1}
                            """.formatted(operation)));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("the concurrent step reached its checkpoint").isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private String seedAccount() {
        String account = "trash_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '清理測試', '0900000000', ?, '2000-01-01', 'ADMIN', 1, 0, 0,
                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid");
        accounts.add(account);
        return account;
    }

    private long seedQuiz(String owner, LocalDateTime deletedAt) {
        String shareCode = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO quiz (title, description, start_date, end_date, is_published, created_by, owner_account,
                    share_code, version, deleted_at, deleted_by, created_at, updated_at)
                VALUES ('清理測試', '測試用', '2024-01-01', '2024-01-02', 0, ?, ?, ?, 1, ?, ?, UTC_TIMESTAMP(3),
                    UTC_TIMESTAMP(3))
                """, owner, owner, shareCode, deletedAt, owner);
        long id = jdbc.queryForObject("SELECT id FROM quiz WHERE share_code = ?", Long.class, shareCode);
        quizIds.add(id);
        return id;
    }

    private ResponseRows seedResponse(long quiz, String respondent) {
        jdbc.update("INSERT INTO question (quiz_id, question_no, title, type) VALUES (?, 1, '單選題', 'SINGLE')", quiz);
        long question = jdbc.queryForObject("SELECT id FROM question WHERE quiz_id = ?", Long.class, quiz);
        jdbc.update("INSERT INTO question_option (question_id, option_no, option_text) VALUES (?, 1, '測試選項')", question);
        long option = jdbc.queryForObject("SELECT id FROM question_option WHERE question_id = ?", Long.class, question);
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot, phone_snapshot,
                    email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '測試作答', '0900000000', 'test@example.invalid', 23, UTC_TIMESTAMP(3))
                """, quiz, respondent);
        long submission = jdbc.queryForObject("SELECT id FROM quiz_submission WHERE quiz_id = ?", Long.class, quiz);
        jdbc.update("INSERT INTO quiz_answer_detail (submission_id, question_id, selected_option_id) VALUES (?, ?, ?)",
                submission, question, option);
        return new ResponseRows(submission, question, option);
    }

    private void assertPurged(long quiz, ResponseRows rows) {
        assertThat(count("SELECT COUNT(*) FROM quiz WHERE id = ?", quiz)).isZero();
        assertThat(count("SELECT COUNT(*) FROM quiz_submission WHERE id = ?", rows.submissionId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM quiz_answer_detail WHERE submission_id = ?", rows.submissionId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM question WHERE id = ?", rows.questionId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM question_option WHERE id = ?", rows.optionId())).isZero();
    }

    private int count(String sql, long id) {
        return jdbc.queryForObject(sql, Integer.class, id);
    }

    private record ResponseRows(long submissionId, long questionId, long optionId) {
    }
}
