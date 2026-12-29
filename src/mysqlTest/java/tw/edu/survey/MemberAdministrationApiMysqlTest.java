package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.LocalDateTime;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class MemberAdministrationApiMysqlTest {
    private static final String SUSPEND_PATH = "/api/super-admin/members/{account}/suspend";
    private static final String DEMOTE_PATH = "/api/super-admin/members/{account}/demote";
    private static final String UNSUSPEND_PATH = "/api/super-admin/members/{account}/unsuspend";
    private static final String RETURN_PATH = "/api/super-admin/quizzes/{id}/return";
    private static final int INITIAL_AUTH_VERSION = 4;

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
    private final List<String> fixtureShareCodes = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @AfterEach
    void removeCommittedFixtures() {
        for (String shareCode : fixtureShareCodes) {
            jdbc.update("DELETE FROM quiz WHERE share_code = ?", shareCode);
        }
        for (String account : fixtureAccounts) {
            jdbc.update("DELETE FROM quiz_user WHERE account = ?", account);
        }
    }

    @Test
    void invalidatesOldJwtAndTransfersPublishedDraftAndTrashedQuizzes() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String respondent = createAccount("MEMBER", true, false);
        String password = "SuspendTest9";
        jdbc.update("UPDATE quiz_user SET password = ? WHERE account = ?", passwordEncoder.encode(password), target);
        String oldToken = issue(target);
        long published = createQuiz(target, target, true, false, 7);
        long draft = createQuiz(target, target, false, false, 10);
        long trashed = createQuiz(target, target, false, true, 12);
        long alreadyOwnedByActor = createQuiz(target, actor, true, false, 3);
        QuizState beforeTrashed = quizState(trashed);
        QuizState unrelated = quizState(alreadyOwnedByActor);
        String shareCode = quizState(published).shareCode();
        jdbc.update("""
                INSERT INTO quiz_submission (quiz_id, user_account, submit_time, name_snapshot,
                    phone_snapshot, email_snapshot, age_snapshot, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(), '填答快照', '0900000000', 'snapshot@example.invalid', 21,
                    UTC_TIMESTAMP(3))
                """, published, respondent);
        var submission = jdbc.queryForMap("SELECT * FROM quiz_submission WHERE quiz_id = ?", published);

        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isOk());
        suspend(issue(actor), target, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(target))
                .andExpect(jsonPath("$.data.suspended").value(true))
                .andExpect(jsonPath("$.data.takeoverAccount").value(actor))
                .andExpect(jsonPath("$.data.transferredQuizCount").value(3));

        assertThat(memberState(target)).containsEntry("role", "ADMIN")
                .containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
        assertThat(isSuspended(target)).isTrue();
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"%s\",\"password\":\"%s\"}".formatted(target, password)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("帳號已停權"));

        assertTransferred(published, actor, target, 8);
        assertTransferred(draft, actor, target, 11);
        assertTransferred(trashed, actor, target, 13);
        assertThat(quizState(published).shareCode()).isEqualTo(shareCode);
        assertThat(quizState(trashed).deletedAt()).isEqualTo(beforeTrashed.deletedAt());
        assertThat(quizState(trashed).deletedBy()).isEqualTo(beforeTrashed.deletedBy());
        assertThat(quizState(alreadyOwnedByActor)).isEqualTo(unrelated);
        assertThat(jdbc.queryForMap("SELECT * FROM quiz_submission WHERE quiz_id = ?", published)).isEqualTo(submission);

        suspend(issue(actor), target, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("會員已停權"));
        assertThat(memberState(target)).containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
        assertThat(quizState(published).version()).isEqualTo(8);
    }

    @Test
    void rejectsUnauthorizedUsersAndInvalidRecipientsWithoutChangingState() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String member = createAccount("MEMBER", true, false);
        String suspendedAdmin = createAccount("SUPER_ADMIN", true, true);
        String unverified = createAccount("SUPER_ADMIN", false, false);
        long quiz = createQuiz(target, target, true, false, 7);
        QuizState before = quizState(quiz);
        var memberBefore = memberState(target);

        mvc.perform(post(SUSPEND_PATH, target)).andExpect(status().isUnauthorized());
        for (String forbidden : List.of(target, member)) {
            suspend(issue(forbidden), target, null).andExpect(status().isForbidden());
        }
        String token = issue(actor);
        for (String invalid : List.of(target, member, suspendedAdmin, unverified, "missing_" + UUID.randomUUID().toString().replace("-", ""))) {
            suspend(token, target, invalid).andExpect(status().isConflict());
        }
        suspend(token, "bad-name", null).andExpect(status().isBadRequest());
        suspend(token, "unknown_" + UUID.randomUUID().toString().replace("-", ""), null)
                .andExpect(status().isNotFound());

        assertThat(quizState(quiz)).isEqualTo(before);
        assertThat(memberState(target)).isEqualTo(memberBefore);
        assertThat(isSuspended(target)).isFalse();
    }

    @Test
    void acceptsExplicitRecipientAndRequiresAnotherActiveSuperAdminForSelfSuspension() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String recipient = createAccount("SUPER_ADMIN", true, false);
        long quiz = createQuiz(actor, actor, true, false, 7);
        String token = issue(actor);

        suspend(token, actor, null).andExpect(status().isConflict());
        assertThat(isSuspended(actor)).isFalse();
        assertThat(quizState(quiz).owner()).isEqualTo(actor);

        suspend(token, actor, recipient).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.takeoverAccount").value(recipient));
        assertTransferred(quiz, recipient, actor, 8);
        assertThat(isSuspended(actor)).isTrue();
        assertThat(isSuspended(recipient)).isFalse();
        mvc.perform(get("/api/super-admin/access").header(HttpHeaders.AUTHORIZATION, bearer(issue(recipient))))
                .andExpect(status().isNoContent());
    }

    @Test
    void concurrentSuspensionsOfTheSameAccountTransferOnlyOnce() throws Exception {
        String firstActor = createAccount("SUPER_ADMIN", true, false);
        String secondActor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        long quiz = createQuiz(target, target, true, false, 7);

        var results = race(() -> suspend(issue(firstActor), target, null),
                () -> suspend(issue(secondActor), target, null));
        assertThat(results).containsExactlyInAnyOrder(200, 409);
        String winner = results.get(0) == 200 ? firstActor : secondActor;
        assertTransferred(quiz, winner, target, 8);
        assertThat(isSuspended(target)).isTrue();
        assertThat(memberState(target)).containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
    }

    @Test
    void concurrentCrossSuspensionsLeaveAnActiveSuperAdmin() throws Exception {
        String firstActor = createAccount("SUPER_ADMIN", true, false);
        String secondActor = createAccount("SUPER_ADMIN", true, false);
        long firstQuiz = createQuiz(firstActor, firstActor, true, false, 7);
        long secondQuiz = createQuiz(secondActor, secondActor, true, false, 7);
        String firstToken = issue(firstActor);
        String secondToken = issue(secondActor);

        var results = race(() -> suspend(firstToken, secondActor, null),
                () -> suspend(secondToken, firstActor, null));
        assertThat(results).contains(200);
        boolean firstWins = results.get(0) == 200;
        int loserStatus = firstWins ? results.get(1) : results.get(0);
        assertThat(loserStatus).isIn(401, 403);
        assertThat(isSuspended(firstActor)).isEqualTo(!firstWins);
        assertThat(isSuspended(secondActor)).isEqualTo(firstWins);
        assertTransferred(firstWins ? secondQuiz : firstQuiz, firstWins ? firstActor : secondActor,
                firstWins ? secondActor : firstActor, 8);
        QuizState winnerQuiz = quizState(firstWins ? firstQuiz : secondQuiz);
        assertThat(winnerQuiz.published()).isTrue();
        assertThat(winnerQuiz.version()).isEqualTo(7);
        mvc.perform(get("/api/super-admin/access")
                .header(HttpHeaders.AUTHORIZATION, bearer(firstWins ? firstToken : secondToken)))
                .andExpect(status().isNoContent());
    }

    @Test
    void databaseFailureDuringTakeoverRollsBackSuspensionAndAllQuizChanges() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String oldToken = issue(target);
        long transferable = createQuiz(target, target, true, false, 7);
        // This fixture makes the real MySQL version increment fail after the account update is flushed.
        long blocked = createQuiz(target, target, true, false, Long.MAX_VALUE);
        QuizState transferableBefore = quizState(transferable);
        QuizState blockedBefore = quizState(blocked);
        var accountBefore = memberState(target);

        assertThatThrownBy(() -> suspend(issue(actor), target, null))
                .hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("BIGINT value is out of range");

        assertThat(memberState(target)).isEqualTo(accountBefore);
        assertThat(isSuspended(target)).isFalse();
        assertThat(quizState(transferable)).isEqualTo(transferableBefore);
        assertThat(quizState(blocked)).isEqualTo(blockedBefore);
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isOk());

        jdbc.update("UPDATE quiz SET version = 7 WHERE id = ?", blocked);
        suspend(issue(actor), target, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transferredQuizCount").value(2));
        assertTransferred(transferable, actor, target, 8);
        assertTransferred(blocked, actor, target, 8);
    }

    @Test
    void demotionInvalidatesAdminJwtAndReloginReturnsMember() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String recipient = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String password = "DemoteTest9";
        jdbc.update("UPDATE quiz_user SET password = ? WHERE account = ?", passwordEncoder.encode(password), target);
        String oldToken = loginAs(target, password, "ADMIN");
        long published = createQuiz(target, target, true, false, 7);
        long trashed = createQuiz(target, target, false, true, 3);
        QuizState beforeTrash = quizState(trashed);
        QuizState beforePublished = quizState(published);
        mvc.perform(get("/api/admin/access").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isNoContent());

        demote(issue(actor), target, recipient).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(target))
                .andExpect(jsonPath("$.data.role").value("MEMBER"))
                .andExpect(jsonPath("$.data.takeoverAccount").value(recipient))
                .andExpect(jsonPath("$.data.transferredQuizCount").value(2));

        assertThat(memberState(target)).containsEntry("role", "MEMBER")
                .containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
        assertThat(isSuspended(target)).isFalse();
        assertTransferred(published, recipient, target, 8);
        assertTransferred(trashed, recipient, target, 4);
        assertThat(quizState(trashed).deletedAt()).isEqualTo(beforeTrash.deletedAt());
        assertThat(quizState(trashed).deletedBy()).isEqualTo(beforeTrash.deletedBy());
        assertThat(quizState(published).shareCode()).isEqualTo(beforePublished.shareCode());
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isUnauthorized());
        String newToken = loginAs(target, password, "MEMBER");
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(newToken)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("MEMBER"));
        mvc.perform(get("/api/admin/access").header(HttpHeaders.AUTHORIZATION, bearer(newToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void demotionRequiresASuperAdminAndAnAdminTarget() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String member = createAccount("MEMBER", true, false);
        String otherSuperAdmin = createAccount("SUPER_ADMIN", true, false);
        long quiz = createQuiz(target, target, true, false, 7);
        QuizState beforeQuiz = quizState(quiz);
        var beforeTarget = memberState(target);

        mvc.perform(post(DEMOTE_PATH, target)).andExpect(status().isUnauthorized());
        demote(issue(member), target, null).andExpect(status().isForbidden());
        demote(issue(target), target, null).andExpect(status().isForbidden());

        String token = issue(actor);
        demote(token, member, null).andExpect(status().isConflict());
        demote(token, otherSuperAdmin, null).andExpect(status().isConflict());
        demote(token, target, member).andExpect(status().isConflict());
        assertThat(memberState(target)).isEqualTo(beforeTarget);
        assertThat(quizState(quiz)).isEqualTo(beforeQuiz);
        assertThat(memberState(otherSuperAdmin)).containsEntry("role", "SUPER_ADMIN");
    }

    @Test
    void concurrentDemotionsTransferOnlyOnce() throws Exception {
        String firstActor = createAccount("SUPER_ADMIN", true, false);
        String secondActor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        long quiz = createQuiz(target, target, true, false, 7);

        var results = race(() -> demote(issue(firstActor), target, null),
                () -> demote(issue(secondActor), target, null));
        assertThat(results).containsExactlyInAnyOrder(200, 409);
        String winner = results.get(0) == 200 ? firstActor : secondActor;
        assertTransferred(quiz, winner, target, 8);
        assertThat(memberState(target)).containsEntry("role", "MEMBER")
                .containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
        assertThat(isSuspended(target)).isFalse();
    }

    @Test
    void concurrentSuspensionAndDemotionPreserveBothChangesAndTransferOnlyOnce() throws Exception {
        String suspender = createAccount("SUPER_ADMIN", true, false);
        String demoter = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        long quiz = createQuiz(target, target, true, false, 7);

        var results = race(() -> suspend(issue(suspender), target, null),
                () -> demote(issue(demoter), target, null));
        assertThat(results).containsExactly(200, 200);
        assertThat(isSuspended(target)).isTrue();
        assertThat(memberState(target)).containsEntry("role", "MEMBER")
                .containsEntry("auth_version", INITIAL_AUTH_VERSION + 2);
        QuizState takenOver = quizState(quiz);
        assertThat(takenOver.owner()).isIn(suspender, demoter);
        assertTransferred(quiz, takenOver.owner(), target, 8);
    }

    @Test
    void demotionOfASuspendedAdminPreservesSuspension() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, true);

        demote(issue(actor), target, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("MEMBER"))
                .andExpect(jsonPath("$.data.transferredQuizCount").value(0));
        assertThat(isSuspended(target)).isTrue();
        assertThat(memberState(target)).containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
    }

    @Test
    void databaseFailureDuringDemotionRollsBackRoleVersionAndQuizChanges() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String oldToken = issue(target);
        long transferable = createQuiz(target, target, true, false, 7);
        long blocked = createQuiz(target, target, true, false, Long.MAX_VALUE);
        QuizState transferableBefore = quizState(transferable);
        QuizState blockedBefore = quizState(blocked);
        var accountBefore = memberState(target);

        assertThatThrownBy(() -> demote(issue(actor), target, null))
                .hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("BIGINT value is out of range");
        assertThat(memberState(target)).isEqualTo(accountBefore);
        assertThat(quizState(transferable)).isEqualTo(transferableBefore);
        assertThat(quizState(blocked)).isEqualTo(blockedBefore);
        mvc.perform(get("/api/admin/access").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isNoContent());

        jdbc.update("UPDATE quiz SET version = 7 WHERE id = ?", blocked);
        demote(issue(actor), target, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transferredQuizCount").value(2));
        assertTransferred(transferable, actor, target, 8);
        assertTransferred(blocked, actor, target, 8);
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void restoredAdminCanLogInButOldJwtAndTransferredQuizzesKeepTheirState() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String recipient = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("ADMIN", true, false);
        String password = "RestoreTest9";
        jdbc.update("UPDATE quiz_user SET password = ? WHERE account = ?", passwordEncoder.encode(password), target);
        String oldJwt = loginAs(target, password, "ADMIN");
        long published = createQuiz(target, target, true, false, 7);
        long trashed = createQuiz(target, target, false, true, 3);

        suspend(issue(actor), target, recipient).andExpect(status().isOk());
        QuizState takenOver = quizState(published);
        QuizState takenOverTrash = quizState(trashed);
        assertTransferred(published, recipient, target, 8);
        assertTransferred(trashed, recipient, target, 4);
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldJwt)))
                .andExpect(status().isUnauthorized());

        unsuspend(issue(actor), target).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(target))
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.suspended").value(false));
        assertThat(isSuspended(target)).isFalse();
        assertThat(memberState(target)).containsEntry("role", "ADMIN")
                .containsEntry("auth_version", INITIAL_AUTH_VERSION + 2);
        String newJwt = loginAs(target, password, "ADMIN");
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(newJwt)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("ADMIN"));
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(oldJwt)))
                .andExpect(status().isUnauthorized());
        var priorVersion = jwtIssuer.issue(new AuthenticatedUser(target, "ADMIN", INITIAL_AUTH_VERSION + 1)).value();
        mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(priorVersion)))
                .andExpect(status().isUnauthorized());

        assertThat(quizState(published)).isEqualTo(takenOver);
        assertThat(quizState(trashed)).isEqualTo(takenOverTrash);
    }

    @Test
    void unsuspendRequiresSuperAdminAndASuspendedTarget() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String member = createAccount("MEMBER", true, false);
        String admin = createAccount("ADMIN", true, false);
        String target = createAccount("MEMBER", true, true);
        var before = memberState(target);
        mvc.perform(post(UNSUSPEND_PATH, target)).andExpect(status().isUnauthorized());
        unsuspend(issue(member), target).andExpect(status().isForbidden());
        unsuspend(issue(admin), target).andExpect(status().isForbidden());
        assertThat(memberState(target)).isEqualTo(before);

        String token = issue(actor);
        unsuspend(token, member).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("會員目前未停權"));
        unsuspend(token, "unknown_" + UUID.randomUUID().toString().replace("-", ""))
                .andExpect(status().isNotFound());
        unsuspend(token, "bad-name").andExpect(status().isBadRequest());
    }

    @Test
    void concurrentUnsuspensionsOnlyIncrementTheLoginVersionOnce() throws Exception {
        String firstActor = createAccount("SUPER_ADMIN", true, false);
        String secondActor = createAccount("SUPER_ADMIN", true, false);
        String target = createAccount("MEMBER", true, true);

        var results = race(() -> unsuspend(issue(firstActor), target),
                () -> unsuspend(issue(secondActor), target));
        assertThat(results).containsExactlyInAnyOrder(200, 409);
        assertThat(isSuspended(target)).isFalse();
        assertThat(memberState(target)).containsEntry("role", "MEMBER")
                .containsEntry("auth_version", INITIAL_AUTH_VERSION + 1);
    }

    @Test
    void returnsQuizToRestoredFormerManagerAndKeepsItUnpublished() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String recipient = createAccount("ADMIN", true, false);
        String creator = createAccount("ADMIN", true, false);
        long quiz = createQuiz(creator, recipient, true, false, 7);
        long trash = createQuiz(creator, recipient, false, true, 8);
        var deleted = quizState(trash);
        String token = issue(actor);
        suspend(token, recipient, null).andExpect(status().isOk());
        assertTransferred(quiz, actor, creator, 8);
        returnQuiz(token, quiz).andExpect(status().isConflict());
        assertTransferred(quiz, actor, creator, 8);

        unsuspend(token, recipient).andExpect(status().isOk());
        returnQuiz(token, quiz).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quizId").value(quiz))
                .andExpect(jsonPath("$.data.ownerAccount").value(recipient))
                .andExpect(jsonPath("$.data.published").value(false));
        assertTransferred(quiz, recipient, creator, 9);
        returnQuiz(token, trash).andExpect(status().isOk());
        assertTransferred(trash, recipient, creator, 10);
        assertThat(quizState(trash).deletedAt()).isEqualTo(deleted.deletedAt());
        assertThat(quizState(trash).deletedBy()).isEqualTo(deleted.deletedBy());
        assertThat(quizState(trash).shareCode()).isEqualTo(deleted.shareCode());
        returnQuiz(token, quiz).andExpect(status().isConflict());
        assertThat(quizState(quiz).version()).isEqualTo(9);
    }

    @Test
    void blocksUnprivilegedActorsAndMissingOrIneligibleReturnState() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String recipient = createAccount("ADMIN", true, false);
        String member = createAccount("MEMBER", true, false);
        long quiz = createQuiz(recipient, recipient, true, false, 7);
        long legacy = createQuiz(recipient, actor, false, false, 7);
        String token = issue(actor);
        suspend(token, recipient, null).andExpect(status().isOk());
        unsuspend(token, recipient).andExpect(status().isOk());

        mvc.perform(post(RETURN_PATH, quiz)).andExpect(status().isUnauthorized());
        returnQuiz(issue(member), quiz).andExpect(status().isForbidden());
        String currentAdminToken = jwtIssuer.issue(new AuthenticatedUser(recipient, "ADMIN", INITIAL_AUTH_VERSION + 2)).value();
        returnQuiz(currentAdminToken, quiz).andExpect(status().isForbidden());
        returnQuiz(token, legacy).andExpect(status().isConflict());
        returnQuiz(token, Long.MAX_VALUE).andExpect(status().isNotFound());

        jdbc.update("UPDATE quiz_user SET is_verified = 0 WHERE account = ?", recipient);
        returnQuiz(token, quiz).andExpect(status().isConflict());
        jdbc.update("UPDATE quiz_user SET is_verified = 1 WHERE account = ?", recipient);
        demote(token, recipient, null).andExpect(status().isOk());
        returnQuiz(token, quiz).andExpect(status().isConflict());
        assertTransferred(quiz, actor, recipient, 8);
        assertTransferred(legacy, actor, recipient, 7);
    }

    @Test
    void concurrentReturnsTransferOnlyOnce() throws Exception {
        String actor = createAccount("SUPER_ADMIN", true, false);
        String otherActor = createAccount("SUPER_ADMIN", true, false);
        String recipient = createAccount("ADMIN", true, false);
        long quiz = createQuiz(recipient, recipient, true, false, 7);
        String token = issue(actor);
        suspend(token, recipient, null).andExpect(status().isOk());
        unsuspend(token, recipient).andExpect(status().isOk());

        assertThat(race(() -> returnQuiz(token, quiz), () -> returnQuiz(issue(otherActor), quiz)))
                .containsExactlyInAnyOrder(200, 409);
        assertTransferred(quiz, recipient, recipient, 9);
    }

    private ResultActions returnQuiz(String token, long id) throws Exception {
        return mvc.perform(post(RETURN_PATH, id).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unsuspend(String token, String target) throws Exception {
        return mvc.perform(post(UNSUSPEND_PATH, target).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private List<Integer> race(Callable<ResultActions> firstOperation, Callable<ResultActions> secondOperation)
            throws Exception {
        var ready = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(simultaneous(ready, firstOperation));
            var second = executor.submit(simultaneous(ready, secondOperation));
            return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
    }

    private Callable<Integer> simultaneous(CyclicBarrier ready, Callable<ResultActions> operation) {
        return () -> {
            ready.await(10, TimeUnit.SECONDS);
            return operation.call().andReturn().getResponse().getStatus();
        };
    }

    private ResultActions suspend(String token, String target, String recipient) throws Exception {
        return changeMember(SUSPEND_PATH, token, target, recipient);
    }

    private ResultActions demote(String token, String target, String recipient) throws Exception {
        return changeMember(DEMOTE_PATH, token, target, recipient);
    }

    private ResultActions changeMember(String path, String token, String target, String recipient) throws Exception {
        MockHttpServletRequestBuilder request = post(path, target).header(HttpHeaders.AUTHORIZATION, bearer(token));
        if (recipient != null) {
            request.contentType(MediaType.APPLICATION_JSON)
                    .content("{\"takeoverAccount\":\"%s\"}".formatted(recipient));
        }
        return mvc.perform(request);
    }

    private String loginAs(String account, String password, String role) throws Exception {
        var response = mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"%s\",\"password\":\"%s\"}".formatted(account, password)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value(role))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.read(response, "$.data.token");
    }

    private String issue(String account) {
        return jwtIssuer.issue(new AuthenticatedUser(account, "MEMBER", INITIAL_AUTH_VERSION)).value();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private Map<String, Object> memberState(String account) {
        return jdbc.queryForMap("""
                SELECT role, is_suspended, auth_version, updated_at FROM quiz_user WHERE account = ?
                """, account);
    }

    private boolean isSuspended(String account) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT is_suspended FROM quiz_user WHERE account = ?", Boolean.class, account));
    }

    private void assertTransferred(long quiz, String owner, String creator, long version) {
        QuizState state = quizState(quiz);
        assertThat(state.owner()).isEqualTo(owner);
        assertThat(state.creator()).isEqualTo(creator);
        assertThat(state.published()).isFalse();
        assertThat(state.version()).isEqualTo(version);
    }

    private QuizState quizState(long id) {
        return jdbc.queryForObject("""
                SELECT owner_account, created_by, is_published, version, share_code, deleted_at, deleted_by, updated_at
                FROM quiz WHERE id = ?
                """, (row, index) -> new QuizState(row.getString("owner_account"), row.getString("created_by"),
                row.getBoolean("is_published"), row.getLong("version"), row.getString("share_code"),
                row.getObject("deleted_at", LocalDateTime.class), row.getString("deleted_by"),
                row.getObject("updated_at", LocalDateTime.class)), id);
    }

    private long createQuiz(String creator, String owner, boolean published, boolean trashed, long version) {
        String shareCode = UUID.randomUUID().toString();
        fixtureShareCodes.add(shareCode);
        jdbc.update("""
                INSERT INTO quiz (title, description, start_date, end_date, is_published, created_by, owner_account,
                    share_code, version, deleted_at, deleted_by, created_at, updated_at)
                VALUES ('停權接管測試', 'fixture', '2000-01-01', '2099-12-31', ?, ?, ?, ?, ?,
                    IF(?, UTC_TIMESTAMP(3), NULL), ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, published, creator, owner, shareCode, version, trashed, trashed ? owner : null);
        return jdbc.queryForObject("SELECT id FROM quiz WHERE share_code = ?", Long.class, shareCode);
    }

    private String createAccount(String role, boolean verified, boolean suspended) {
        String account = "suspend_" + UUID.randomUUID().toString().replace("-", "");
        fixtureAccounts.add(account);
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '停權測試', '0900000000', ?, '2000-01-01', ?, ?, ?, ?,
                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid", role, verified, suspended, INITIAL_AUTH_VERSION);
        return account;
    }

    private record QuizState(String owner, String creator, boolean published, long version, String shareCode,
            LocalDateTime deletedAt, String deletedBy, LocalDateTime updatedAt) {
    }
}
