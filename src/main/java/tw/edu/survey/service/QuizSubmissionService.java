package tw.edu.survey.service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;
import tw.edu.survey.dao.QuizAnswerDetailDao;
import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizOperationDao;
import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.Quiz;
import tw.edu.survey.entity.QuizAnswerDetail;
import tw.edu.survey.entity.QuizOperation;
import tw.edu.survey.entity.QuizOperationId;
import tw.edu.survey.entity.QuizSubmission;
import tw.edu.survey.entity.QuizUser;
import tw.edu.survey.service.QuizQuestionReader.Item;

@Service
public class QuizSubmissionService {
    private static final String SUBMIT_ACTION = "SUBMIT";
    private static final String EDIT_ACTION = "EDIT_SUBMISSION";
    private static final ZoneId SURVEY_ZONE = ZoneId.of("Asia/Taipei");

    private final QuizDao quizzes;
    private final QuizUserDao users;
    private final QuizQuestionReader questions;
    private final QuizSubmissionDao submissions;
    private final QuizAnswerDetailDao details;
    private final QuizSubmissionDirectoryDao directory;
    private final QuizOperationDao operations;
    private final JsonMapper json;

    QuizSubmissionService(QuizDao quizzes, QuizUserDao users, QuizQuestionReader questions,
            QuizSubmissionDao submissions, QuizAnswerDetailDao details, QuizSubmissionDirectoryDao directory,
            QuizOperationDao operations, JsonMapper json) {
        this.quizzes = quizzes;
        this.users = users;
        this.questions = questions;
        this.submissions = submissions;
        this.details = details;
        this.directory = directory;
        this.operations = operations;
        this.json = json;
    }

    // Read the response version and its details from the same database snapshot.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OwnSubmission findOwn(String account, String shareCode) {
        var submission = submissions.findOwnByShareCode(account, shareCode)
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到本人的填答紀錄"));
        var answers = directory.findAnswers(submission.quizId(), submission.id()).stream()
                .map(answer -> new OwnAnswer(answer.questionId(), answer.selectedOptionId(), answer.answerText(),
                        answer.questionNo(), answer.questionTitle(), answer.selectedOptionText()))
                .toList();
        return new OwnSubmission(submission.id(), submission.quizId(), submission.submitTime().toInstant(ZoneOffset.UTC),
                submission.version(), answers);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Receipt submit(String account, String shareCode, UUID operationId, long version, List<Answer> answers) {
        var respondent = lockRespondent(account);
        var quiz = lockEligibleQuiz(account, shareCode);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] hash = fingerprint(new SubmissionRequest(quiz.id(), version, orderedAnswers(answers)));
        var previous = replay(key, SUBMIT_ACTION, hash, Receipt.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var today = now.atZone(SURVEY_ZONE).toLocalDate();
        requireOpenVersion(quiz, today, version);
        if (submissions.existsByQuizIdAndUserAccount(quiz.id(), account)) {
            throw new Rejected(HttpStatus.CONFLICT, "此帳號已填答過問卷");
        }

        var validated = validateAnswers(questions.findByQuizId(quiz.id()), answers);
        short age = (short) Period.between(respondent.birthDate(), today).getYears();
        // The original submit_time column stores UTC with second precision.
        Instant submittedAt = now.truncatedTo(ChronoUnit.SECONDS);
        var submission = submissions.saveAndFlush(QuizSubmission.firstResponse(quiz.id(), respondent, age,
                LocalDateTime.ofInstant(submittedAt, ZoneOffset.UTC)));
        details.saveAll(validated.stream()
                .map(answer -> QuizAnswerDetail.create(submission.id(), answer.questionId(), answer.optionId(), answer.text()))
                .toList());
        var result = new Receipt(submission.id(), quiz.id(), version, submittedAt);
        recordOperation(key, SUBMIT_ACTION, quiz.id(), hash, result, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EditReceipt editOwn(String account, String shareCode, UUID operationId, long version,
            long submissionVersion, List<Answer> answers) {
        lockRespondent(account);
        var quiz = lockEligibleQuiz(account, shareCode);
        var submission = submissions.findByQuizIdAndUserAccount(quiz.id(), account)
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到本人的填答紀錄"));
        var key = new QuizOperationId(account, operationId.toString());
        byte[] hash = fingerprint(new EditRequest(submission.id(), version, submissionVersion, orderedAnswers(answers)));
        var previous = replay(key, EDIT_ACTION, hash, EditReceipt.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        requireOpenVersion(quiz, now.atZone(SURVEY_ZONE).toLocalDate(), version);
        if (submission.version() != submissionVersion) {
            throw staleSubmission();
        }
        var validated = validateAnswers(questions.findByQuizId(quiz.id()), answers);
        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        if (submissions.advanceVersion(submission.id(), account, submissionVersion, updatedAt) != 1) {
            throw staleSubmission();
        }
        updateDetails(submission.id(), validated);

        var result = new EditReceipt(submission.id(), quiz.id(), submission.submitTime().toInstant(ZoneOffset.UTC),
                Math.incrementExact(submissionVersion), now);
        recordOperation(key, EDIT_ACTION, quiz.id(), hash, result, updatedAt);
        return result;
    }

    private QuizUser lockRespondent(String account) {
        // Acquire the account lock before the quiz lock on both submission write paths.
        return users.lockAccount(account)
                .filter(user -> user.account().equals(account) && user.isVerified() && !user.isSuspended())
                .orElseThrow(() -> new Rejected(HttpStatus.FORBIDDEN, "帳號目前無法填答"));
    }

    private Quiz lockEligibleQuiz(String account, String shareCode) {
        var quiz = quizzes.lockByShareCode(shareCode).orElseThrow(QuizSubmissionService::unavailable);
        if (!quiz.allowsAnswerFrom(account)) {
            throw new Rejected(HttpStatus.FORBIDDEN, "問卷建立者與現任管理者無法填答此問卷");
        }
        return quiz;
    }

    private static void requireOpenVersion(Quiz quiz, LocalDate today, long version) {
        if (!quiz.isOpenOn(today)) {
            throw unavailable();
        }
        if (quiz.version() != version) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷版本已變更，請重新載入");
        }
    }

    private void updateDetails(long submissionId, List<Detail> validated) {
        var pending = new LinkedHashMap<DetailKey, Detail>();
        for (var answer : validated) {
            pending.put(new DetailKey(answer.questionId(), answer.optionId()), answer);
        }
        var removed = new ArrayList<QuizAnswerDetail>();
        for (var stored : details.findBySubmissionIdOrderByQuestionIdAscIdAsc(submissionId)) {
            var answer = pending.remove(new DetailKey(stored.questionId(), stored.selectedOptionId()));
            if (answer == null) {
                removed.add(stored);
            } else if (answer.optionId() == null) {
                stored.reviseText(answer.text());
            }
        }
        details.deleteAll(removed);
        details.saveAll(pending.values().stream()
                .map(answer -> QuizAnswerDetail.create(submissionId, answer.questionId(), answer.optionId(), answer.text()))
                .toList());
    }

    private <T> Optional<T> replay(QuizOperationId key, String action, byte[] hash, Class<T> resultType) {
        return operations.findById(key).map(operation -> {
            if (!action.equals(operation.action()) || !MessageDigest.isEqual(hash, operation.requestHash())) {
                throw new Rejected(HttpStatus.CONFLICT, "此操作編號已用於其他請求");
            }
            return json.readValue(operation.resultJson(), resultType);
        });
    }

    private void recordOperation(QuizOperationId key, String action, long quizId, byte[] hash,
            Object result, LocalDateTime updatedAt) {
        operations.save(QuizOperation.completed(key, action, quizId, hash, json.writeValueAsString(result), updatedAt));
    }

    private static Rejected staleSubmission() {
        return new Rejected(HttpStatus.CONFLICT, "回覆版本已變更，請重新載入");
    }

    private static List<Detail> validateAnswers(List<Item> questions, List<Answer> answers) {
        var byQuestion = new HashMap<Long, Answer>();
        for (var answer : answers) {
            if (byQuestion.putIfAbsent(answer.questionId(), answer) != null) {
                throw new Rejected(HttpStatus.BAD_REQUEST, "同一題只能提供一組答案");
            }
        }
        var result = new ArrayList<Detail>();
        for (var question : questions) {
            var answer = byQuestion.remove(question.id());
            if (answer == null) {
                requireOptional(question);
                continue;
            }
            var selected = optionIds(answer);
            switch (question.type()) {
                case "TEXT" -> validateText(question, answer.answerText(), selected, result);
                case "SINGLE", "MULTIPLE" -> validateChoices(question, answer.answerText(), selected, result);
                default -> throw invalidAnswer(question, "題型無效");
            }
        }
        if (!byQuestion.isEmpty()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "答案包含不屬於此問卷的題目");
        }
        return result;
    }

    private static void validateText(Item question, String text, List<Long> selected, List<Detail> result) {
        if (!selected.isEmpty()) {
            throw invalidAnswer(question, "文字題不得帶選項");
        }
        if (text == null || text.isBlank()) {
            requireOptional(question);
            return;
        }
        result.add(new Detail(question.id(), null, text));
    }

    private static void validateChoices(Item question, String text, List<Long> selected, List<Detail> result) {
        if (text != null) {
            throw invalidAnswer(question, "選擇題不得帶文字答案");
        }
        if (selected.isEmpty()) {
            requireOptional(question);
            return;
        }
        if ("SINGLE".equals(question.type()) && selected.size() != 1) {
            throw invalidAnswer(question, "單選題只能選一個選項");
        }
        if (new HashSet<>(selected).size() != selected.size()) {
            throw invalidAnswer(question, "選項不可重複");
        }
        var allowed = new HashSet<Long>();
        for (var option : question.options()) {
            allowed.add(option.id());
        }
        if (!allowed.containsAll(selected)) {
            throw invalidAnswer(question, "所選選項不屬於本題");
        }
        for (long optionId : selected) {
            result.add(new Detail(question.id(), optionId, null));
        }
    }

    private static List<Long> optionIds(Answer answer) {
        return answer.selectedOptionIds() == null ? List.of() : answer.selectedOptionIds();
    }

    private static void requireOptional(Item question) {
        if (question.required()) {
            throw invalidAnswer(question, "必填題尚未作答");
        }
    }

    private static Rejected invalidAnswer(Item question, String message) {
        return new Rejected(HttpStatus.BAD_REQUEST, "第 " + question.questionNo() + " 題：" + message);
    }

    private static Rejected unavailable() {
        return new Rejected(HttpStatus.NOT_FOUND, "找不到開放填答的問卷");
    }

    private static List<Answer> orderedAnswers(List<Answer> answers) {
        return answers.stream()
                .map(answer -> new Answer(answer.questionId(), optionIds(answer).stream().sorted().toList(), answer.answerText()))
                .sorted(Comparator.comparingLong(Answer::questionId))
                .toList();
    }

    private byte[] fingerprint(Object request) {
        byte[] payload = json.writeValueAsBytes(request);
        try {
            return MessageDigest.getInstance("SHA-256").digest(payload);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable.", failure);
        }
    }

    public record Answer(@NotNull @Positive Long questionId,
            @Size(max = 30) List<@NotNull @Positive Long> selectedOptionIds,
            @CodePointLength(max = 2000) String answerText) {
    }

    public record Receipt(long submissionId, long quizId, long version, Instant submittedAt) {
    }

    public record OwnSubmission(long submissionId, long quizId, Instant submittedAt, long submissionVersion,
            List<OwnAnswer> answers) {
    }

    public record OwnAnswer(long questionId, Long selectedOptionId, String answerText,
            int questionNo, String questionTitle, String selectedOptionText) {
    }

    private record Detail(long questionId, Long optionId, String text) {
    }

    public record EditReceipt(long submissionId, long quizId, Instant submittedAt, long submissionVersion, Instant updatedAt) {
    }

    private record DetailKey(long questionId, Long optionId) {
    }

    private record EditRequest(long submissionId, long version, long submissionVersion, List<Answer> answers) {
    }

    private record SubmissionRequest(long quizId, long version, List<Answer> answers) {
    }

    public static final class Rejected extends RuntimeException {
        private final HttpStatus status;

        private Rejected(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }
}
