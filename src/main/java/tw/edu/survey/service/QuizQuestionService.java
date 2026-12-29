package tw.edu.survey.service;

import static tw.edu.survey.service.QuizPurgeService.TRASH_RETENTION_DAYS;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;
import tw.edu.survey.dao.QuestionDao;
import tw.edu.survey.dao.QuestionOptionDao;
import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizOperationDao;
import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.Question;
import tw.edu.survey.entity.QuestionOption;
import tw.edu.survey.entity.Quiz;
import tw.edu.survey.entity.QuizOperation;
import tw.edu.survey.entity.QuizOperationId;
import tw.edu.survey.entity.QuizUser;

@Service
public class QuizQuestionService {
    private static final String ADD_ACTION = "ADD_QUESTION";
    private static final String EDIT_ACTION = "EDIT_QUESTION";
    private static final String DELETE_ACTION = "DELETE_QUESTION";
    private static final String REORDER_ACTION = "REORDER_QUESTIONS";
    private static final String EDIT_BASICS_ACTION = "EDIT_BASICS";
    private static final String COPY_ACTION = "COPY";
    private static final String PUBLISH_ACTION = "PUBLISH";
    private static final String UNPUBLISH_ACTION = "UNPUBLISH";
    private static final String TRASH_ACTION = "TRASH";
    private static final String RESTORE_ACTION = "RESTORE";
    private static final String PURGE_ACTION = "PURGE";
    private static final ZoneId SURVEY_ZONE = ZoneId.of("Asia/Taipei");

    private final QuizDao quizzes;
    private final QuizUserDao users;
    private final QuestionDao questions;
    private final QuizQuestionReader questionReader;
    private final QuestionOptionDao options;
    private final QuizSubmissionDao submissions;
    private final QuizOperationDao operations;
    private final QuizPurgeService purge;
    private final JsonMapper json;

    public QuizQuestionService(QuizDao quizzes, QuizUserDao users, QuestionDao questions, QuestionOptionDao options,
            QuizSubmissionDao submissions, QuizOperationDao operations, QuizPurgeService purge,
            QuizQuestionReader questionReader, JsonMapper json) {
        this.quizzes = quizzes;
        this.users = users;
        this.questions = questions;
        this.questionReader = questionReader;
        this.options = options;
        this.submissions = submissions;
        this.operations = operations;
        this.purge = purge;
        this.json = json;
    }

    // Read the operation log after waiting for the locks, even though the owner was read earlier.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AddedQuestion add(String account, long quizId, UUID operationId, long version, String title, Type type,
            boolean required, List<String> optionTexts) {
        var quiz = lockManagedQuiz(account, quizId);
        var change = new QuestionChange(quizId, version, title.strip(), type, required, normalizeOptions(type, optionTexts));
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(change);
        var previous = replay(key, ADD_ACTION, fingerprint, AddedQuestion.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireEditable(quiz, version);
        if (questions.countByQuizId(quizId) >= 100) {
            throw new Rejected(HttpStatus.CONFLICT, "每份問卷最多 100 題");
        }

        int questionNo = Math.incrementExact(questions.lastNumber(quizId));
        var question = questions.save(Question.create(quizId, questionNo, change.title(), type.name(), required));
        var resultOptions = storeOptions(question.id(), change.options(), Map.of());
        return finish(change, question, resultOptions, key, ADD_ACTION, fingerprint);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AddedQuestion edit(String account, long quizId, long questionId, UUID operationId, long version,
            String title, Type type, boolean required, List<String> optionTexts) {
        var quiz = lockManagedQuiz(account, quizId);
        var change = new QuestionChange(quizId, version, title.strip(), type, required, normalizeOptions(type, optionTexts));
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new EditChange(questionId, change));
        var previous = replay(key, EDIT_ACTION, fingerprint, AddedQuestion.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireEditable(quiz, version);
        var question = requireQuestion(quizId, questionId);
        question.revise(change.title(), type.name(), required);
        var retained = prepareOptions(questionId, change.options());
        var resultOptions = storeOptions(questionId, change.options(), retained);
        return finish(change, question, resultOptions, key, EDIT_ACTION, fingerprint);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DeletedQuestion delete(String account, long quizId, long questionId, UUID operationId, long version) {
        if (version < 0) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "問卷版本須為非負整數");
        }
        var quiz = lockManagedQuiz(account, quizId);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new DeleteChange(quizId, questionId, version));
        var previous = replay(key, DELETE_ACTION, fingerprint, DeletedQuestion.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireEditable(quiz, version);
        var question = requireQuestion(quizId, questionId);
        questions.delete(question);
        // The question-option foreign key cascades this delete in the same transaction.
        questions.flush();

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        advanceVersion(quizId, version, updatedAt);
        var result = new DeletedQuestion(questionId, quizId, Math.incrementExact(version), now);
        recordOperation(key, DELETE_ACTION, quizId, fingerprint, result, updatedAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReorderedQuestions reorder(String account, long quizId, UUID operationId, long version, List<Long> questionIds) {
        var quiz = lockManagedQuiz(account, quizId);
        var change = new ReorderChange(quizId, version, List.copyOf(questionIds));
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(change);
        var previous = replay(key, REORDER_ACTION, fingerprint, ReorderedQuestions.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireEditable(quiz, version);
        var positions = reorderQuestions(quizId, change.questionIds());
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        advanceVersion(quizId, version, updatedAt);
        var result = new ReorderedQuestions(quizId, positions, Math.incrementExact(version), now);
        recordOperation(key, REORDER_ACTION, quizId, fingerprint, result, updatedAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EditedQuizBasics editBasics(String account, long quizId, UUID operationId, long version, String title,
            String description, LocalDate startDate, LocalDate endDate) {
        var quiz = lockManagedQuiz(account, quizId);
        var change = new BasicsChange(quizId, version, title == null ? null : title.strip(),
                description == null ? null : description.strip(), startDate, endDate);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(change);
        var previous = replay(key, EDIT_BASICS_ACTION, fingerprint, EditedQuizBasics.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireVersion(quiz, version);
        if (quiz.isTrashed()) {
            throw new Rejected(HttpStatus.CONFLICT, "無法編輯垃圾桶中的問卷");
        }
        if (title == null && description == null && startDate == null && endDate == null) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "請提供至少一項要修改的問卷資料");
        }
        String updatedTitle = Objects.requireNonNullElse(change.title(), quiz.title());
        String updatedDescription = Objects.requireNonNullElse(change.description(), quiz.description());
        LocalDate updatedStart = Objects.requireNonNullElse(change.startDate(), quiz.startDate());
        LocalDate updatedEnd = Objects.requireNonNullElse(change.endDate(), quiz.endDate());
        if (updatedTitle.isBlank() || updatedDescription.isBlank()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "問卷標題與說明不得空白");
        }
        if (!QuizBasicFields.validDates(updatedStart, updatedEnd)) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "請提供有效日期，且結束日期不得早於開始日期");
        }
        if (!QuizBasicFields.fitsDescription(updatedDescription)) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "問卷說明過長");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        if (quizzes.updateBasics(quizId, version, updatedTitle, updatedDescription, updatedStart, updatedEnd, updatedAt) != 1) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷狀態已變更，請重新載入");
        }
        var result = new EditedQuizBasics(quizId, updatedTitle, updatedDescription, updatedStart, updatedEnd,
                quiz.published(), Math.incrementExact(version), now);
        recordOperation(key, EDIT_BASICS_ACTION, quizId, fingerprint, result, updatedAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CopiedQuiz copy(String account, long quizId, UUID operationId) {
        var source = lockManagedQuiz(account, quizId);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new CopyChange(quizId));
        var previous = replay(key, COPY_ACTION, fingerprint, CopiedQuiz.class);
        if (previous.isPresent()) {
            return previous.get();
        }
        if (source.isTrashed()) {
            throw new Rejected(HttpStatus.CONFLICT, "無法複製垃圾桶中的問卷");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var createdAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        var draft = quizzes.saveAndFlush(Quiz.newDraft(source.title(), source.description(), source.startDate(),
                source.endDate(), account, createdAt));
        var sourceQuestions = questionReader.findByQuizId(quizId);
        var newQuestions = questions.saveAllAndFlush(sourceQuestions.stream()
                .map(item -> Question.create(draft.id(), item.questionNo(), item.title(), item.type(), item.required()))
                .toList());
        var questionIds = newQuestions.stream().collect(Collectors.toMap(Question::number, Question::id));
        var newOptions = sourceQuestions.stream()
                .flatMap(item -> item.options().stream()
                        .map(option -> QuestionOption.create(questionIds.get(item.questionNo()), option.optionNo(), option.text())))
                .toList();
        options.saveAll(newOptions);

        var result = new CopiedQuiz(draft.id(), quizId, draft.createdBy(), draft.ownerAccount(), false, "DRAFT",
                draft.version(), draft.shareCode(), now);
        recordOperation(key, COPY_ACTION, draft.id(), fingerprint, result, createdAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PublishedQuiz publish(String account, long quizId, UUID operationId, long version) {
        var quiz = lockManagedQuiz(account, quizId);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new PublishChange(quizId, version));
        var previous = replay(key, PUBLISH_ACTION, fingerprint, PublishedQuiz.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireVersion(quiz, version);
        if (!quiz.isDraft()) {
            throw new Rejected(HttpStatus.CONFLICT, "僅能發布尚未公開且未移入垃圾桶的問卷");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        LocalDate today = now.atZone(SURVEY_ZONE).toLocalDate();
        validatePublication(quiz, today);

        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        if (quizzes.publish(quizId, version, updatedAt) != 1) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷狀態已變更，請重新載入");
        }
        var result = new PublishedQuiz(quizId, true, Math.incrementExact(version), now);
        recordOperation(key, PUBLISH_ACTION, quizId, fingerprint, result, updatedAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UnpublishedQuiz unpublish(String account, long quizId, UUID operationId, long version) {
        var quiz = lockManagedQuiz(account, quizId);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new PublishChange(quizId, version));
        var previous = replay(key, UNPUBLISH_ACTION, fingerprint, UnpublishedQuiz.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireVersion(quiz, version);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        if (quizzes.unpublish(quizId, version, updatedAt) != 1) {
            throw new Rejected(HttpStatus.CONFLICT, "僅能取消發布已發布且未移入垃圾桶的問卷");
        }

        var result = new UnpublishedQuiz(quizId, false, Math.incrementExact(version), now);
        recordOperation(key, UNPUBLISH_ACTION, quizId, fingerprint, result, updatedAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrashedQuiz moveToTrash(String account, long quizId, UUID operationId, long version) {
        var quiz = lockManagedQuiz(account, quizId);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new PublishChange(quizId, version));
        var previous = replay(key, TRASH_ACTION, fingerprint, TrashedQuiz.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireVersion(quiz, version);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var movedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        if (quizzes.moveToTrash(quizId, account, version, movedAt) != 1) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷已移入垃圾桶");
        }
        var result = new TrashedQuiz(quizId, false, Math.incrementExact(version), account, now,
                now.plus(TRASH_RETENTION_DAYS, ChronoUnit.DAYS));
        recordOperation(key, TRASH_ACTION, quizId, fingerprint, result, movedAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestoredQuiz restoreFromTrash(String account, long quizId, UUID operationId, long version) {
        var quiz = lockManagedQuiz(account, quizId);
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new PublishChange(quizId, version));
        var previous = replay(key, RESTORE_ACTION, fingerprint, RestoredQuiz.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        requireVersion(quiz, version);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var restoredAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        var restoreCutoff = restoredAt.minusDays(TRASH_RETENTION_DAYS);
        if (quizzes.restoreFromTrash(quizId, version, restoredAt, restoreCutoff) != 1) {
            throw new Rejected(HttpStatus.CONFLICT, "僅能還原移入垃圾桶未滿 30 天的問卷");
        }

        var result = new RestoredQuiz(quizId, false, Math.incrementExact(version), quiz.shareCode(), now);
        recordOperation(key, RESTORE_ACTION, quizId, fingerprint, result, restoredAt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PurgedQuiz purgeFromTrash(String account, long quizId, UUID operationId, long version, String confirmTitle) {
        var owner = quizzes.findOwnerAccount(quizId);
        var actor = lockManager(account, owner.orElse(account));
        var key = new QuizOperationId(account, operationId.toString());
        byte[] fingerprint = hash(new PurgeChange(quizId, version, confirmTitle));
        var quiz = owner.flatMap(ignored -> quizzes.lockQuiz(quizId));
        if (quiz.isEmpty()) {
            return replay(key, PURGE_ACTION, fingerprint, PurgedQuiz.class)
                    .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到問卷"));
        }

        var target = quiz.get();
        requireCurrentManagement(actor, target, owner.orElseThrow());
        if (!"SUPER_ADMIN".equals(actor.role()) && !target.createdBy().equals(actor.account())) {
            throw new Rejected(HttpStatus.FORBIDDEN, "只有仍具管理權的原建立者或超級管理員可以永久刪除");
        }
        var previous = replay(key, PURGE_ACTION, fingerprint, PurgedQuiz.class);
        if (previous.isPresent()) {
            return previous.get();
        }
        requireVersion(target, version);
        if (!target.isTrashed()) {
            throw new Rejected(HttpStatus.CONFLICT, "僅能永久刪除垃圾桶中的問卷");
        }
        if (!target.title().equals(confirmTitle)) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "輸入的問卷名稱不符");
        }

        Instant purgedAt;
        try {
            purgedAt = purge.purgeLockedQuiz(quizId, version, QuizPurgeService.Trigger.MANUAL);
        } catch (QuizPurgeService.Conflict conflict) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷狀態已變更，請重新載入");
        }
        var result = new PurgedQuiz(quizId, purgedAt);
        // Retain the request fingerprint and original response for account-scoped replay.
        recordOperation(key, PURGE_ACTION, quizId, fingerprint, result, LocalDateTime.ofInstant(purgedAt, ZoneOffset.UTC));
        return result;
    }

    private Quiz lockManagedQuiz(String account, long quizId) {
        String owner = quizzes.findOwnerAccount(quizId)
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到問卷"));
        var actor = lockManager(account, owner);
        var quiz = quizzes.lockQuiz(quizId).orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到問卷"));
        requireCurrentManagement(actor, quiz, owner);
        return quiz;
    }

    private QuizUser lockManager(String account, String owner) {
        // Acquire the account locks before the quiz lock, including on receipt replay.
        return users.lockAccounts(List.of(account, owner)).stream()
                .filter(user -> user.account().equals(account) && user.isVerified() && !user.isSuspended()
                        && ("ADMIN".equals(user.role()) || "SUPER_ADMIN".equals(user.role())))
                .findFirst()
                .orElseThrow(() -> new Rejected(HttpStatus.FORBIDDEN, "權限不足"));
    }

    private static void requireCurrentManagement(QuizUser actor, Quiz quiz, String owner) {
        if (!"SUPER_ADMIN".equals(actor.role()) && !quiz.ownerAccount().equals(actor.account())) {
            throw new Rejected(HttpStatus.FORBIDDEN, "權限不足");
        }
        if (!quiz.ownerAccount().equals(owner)) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷管理者已變更，請重新載入");
        }
    }

    private Question requireQuestion(long quizId, long questionId) {
        return questions.findByIdAndQuizId(questionId, quizId)
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "找不到問卷中的題目"));
    }

    private <T> Optional<T> replay(QuizOperationId key, String action, byte[] fingerprint, Class<T> resultType) {
        return operations.findById(key).map(record -> {
            if (!action.equals(record.action()) || !MessageDigest.isEqual(fingerprint, record.requestHash())) {
                throw new Rejected(HttpStatus.CONFLICT, "此操作編號已用於其他請求");
            }
            return json.readValue(record.resultJson(), resultType);
        });
    }

    private void requireEditable(Quiz quiz, long version) {
        if (!quiz.isDraft() || submissions.existsByQuizId(quiz.id())) {
            throw new Rejected(HttpStatus.CONFLICT, "僅能修改尚無填答的草稿問卷");
        }
        requireVersion(quiz, version);
    }

    private static void requireVersion(Quiz quiz, long version) {
        if (quiz.version() != version) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷版本已變更，請重新載入");
        }
    }

    private void validatePublication(Quiz quiz, LocalDate today) {
        if (quiz.endDate().isBefore(quiz.startDate())) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "截止日期不得早於開始日期");
        }
        if (quiz.endDate().isBefore(today)) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "問卷截止日期已過");
        }

        var quizQuestions = questions.findByQuizIdOrderByQuestionNoAscIdAsc(quiz.id());
        if (quizQuestions.isEmpty() || quizQuestions.size() > 100) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "發布問卷須有 1 至 100 題");
        }
        var questionIds = quizQuestions.stream().map(Question::id).toList();
        var optionTexts = new HashMap<Long, List<String>>();
        for (var option : options.findByQuestionIdInOrderByQuestionIdAscOptionNoAscIdAsc(questionIds)) {
            optionTexts.computeIfAbsent(option.questionId(), id -> new ArrayList<>()).add(option.text());
        }
        for (var question : quizQuestions) {
            if (!validQuestionText(question.title())) {
                throw new Rejected(HttpStatus.BAD_REQUEST, "第 " + question.number() + " 題的題目文字須為 1 至 255 字");
            }
            Type type;
            try {
                type = Type.valueOf(question.type());
            } catch (IllegalArgumentException invalidType) {
                throw new Rejected(HttpStatus.BAD_REQUEST, "第 " + question.number() + " 題的題型無效");
            }
            var texts = optionTexts.getOrDefault(question.id(), List.of());
            if (texts.stream().anyMatch(text -> !validQuestionText(text))) {
                throw new Rejected(HttpStatus.BAD_REQUEST, "第 " + question.number() + " 題的選項文字須為 1 至 255 字");
            }
            try {
                normalizeOptions(type, texts);
            } catch (Rejected invalidOptions) {
                throw new Rejected(invalidOptions.status(), "第 " + question.number() + " 題：" + invalidOptions.getMessage());
            }
        }
    }

    private static boolean validQuestionText(String text) {
        return !text.isBlank() && text.codePointCount(0, text.length()) <= 255;
    }

    private List<QuestionPosition> reorderQuestions(long quizId, List<Long> orderedIds) {
        var byId = new HashMap<Long, Question>();
        var occupied = new HashSet<Integer>();
        for (var question : questions.findByQuizIdOrderByQuestionNoAscIdAsc(quizId)) {
            byId.put(question.id(), question);
            occupied.add(question.number());
        }
        if (orderedIds.size() != byId.size() || !byId.keySet().equals(new HashSet<>(orderedIds))) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "題目順序須完整且不可重複，並皆屬於此問卷");
        }

        // Move affected rows outside all current and final positions before assigning their new numbers.
        int temporary = orderedIds.size() + 1;
        boolean moved = false;
        for (int index = 0; index < orderedIds.size(); index++) {
            var question = byId.get(orderedIds.get(index));
            if (question.number() != index + 1) {
                while (!occupied.add(temporary)) {
                    temporary++;
                }
                question.setNumber(temporary++);
                moved = true;
            }
        }
        if (moved) {
            questions.flush();
        }

        var positions = new ArrayList<QuestionPosition>(orderedIds.size());
        for (int index = 0; index < orderedIds.size(); index++) {
            long id = orderedIds.get(index);
            int number = index + 1;
            byId.get(id).setNumber(number);
            positions.add(new QuestionPosition(id, number));
        }
        if (moved) {
            questions.flush();
        }
        return List.copyOf(positions);
    }

    private Map<String, QuestionOption> prepareOptions(long questionId, List<String> desired) {
        var existing = options.findByQuestionIdInOrderByQuestionIdAscOptionNoAscIdAsc(List.of(questionId));
        var desiredTexts = new HashSet<>(desired);
        var retained = new HashMap<String, QuestionOption>();
        var removed = new ArrayList<QuestionOption>();
        var occupied = new HashSet<Integer>();
        for (var option : existing) {
            occupied.add(option.number());
            String text = option.text().strip();
            if (!desiredTexts.contains(text) || retained.putIfAbsent(text, option) != null) {
                removed.add(option);
            }
        }

        // Vacate changed positions before assigning the final order to avoid unique-key collisions.
        int temporary = desired.size() + 1;
        boolean moved = false;
        for (int index = 0; index < desired.size(); index++) {
            var option = retained.get(desired.get(index));
            if (option != null && option.number() != index + 1) {
                while (!occupied.add(temporary)) {
                    temporary++;
                }
                option.setNumber(temporary++);
                moved = true;
            }
        }
        if (!removed.isEmpty() || moved) {
            options.deleteAll(removed);
            options.flush();
        }
        return retained;
    }

    private List<AddedOption> storeOptions(long questionId, List<String> desired, Map<String, QuestionOption> retained) {
        var result = new ArrayList<AddedOption>(desired.size());
        for (int index = 0; index < desired.size(); index++) {
            int number = index + 1;
            String text = desired.get(index);
            var option = retained.get(text);
            if (option == null) {
                option = options.save(QuestionOption.create(questionId, number, text));
            } else {
                option.revise(number, text);
            }
            result.add(new AddedOption(option.id(), number, text));
        }
        return List.copyOf(result);
    }

    private AddedQuestion finish(QuestionChange change, Question question, List<AddedOption> resultOptions,
            QuizOperationId key, String action, byte[] fingerprint) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        advanceVersion(change.quizId(), change.version(), updatedAt);
        var result = new AddedQuestion(question.id(), change.quizId(), question.number(), change.title(), change.type(),
                change.required(), resultOptions, Math.incrementExact(change.version()), now);
        recordOperation(key, action, change.quizId(), fingerprint, result, updatedAt);
        return result;
    }

    private void advanceVersion(long quizId, long version, LocalDateTime updatedAt) {
        if (quizzes.advanceVersion(quizId, version, updatedAt) != 1) {
            throw new Rejected(HttpStatus.CONFLICT, "問卷版本已變更，請重新載入");
        }
    }

    private void recordOperation(QuizOperationId key, String action, long quizId, byte[] fingerprint,
            Object result, LocalDateTime completedAt) {
        operations.save(QuizOperation.completed(key, action, quizId, fingerprint,
                json.writeValueAsString(result), completedAt));
    }

    private static List<String> normalizeOptions(Type type, List<String> input) {
        List<String> texts = input == null ? List.of() : input.stream().map(String::strip).toList();
        if (type == Type.TEXT) {
            if (!texts.isEmpty()) {
                throw new Rejected(HttpStatus.BAD_REQUEST, "文字題不能有選項");
            }
            return texts;
        }
        if (texts.size() < 2 || texts.size() > 30) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "選擇題須有 2 至 30 個選項");
        }
        if (new HashSet<>(texts).size() != texts.size()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "選項文字不能重複");
        }
        return texts;
    }

    private byte[] hash(Object change) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(change));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable.", failure);
        }
    }

    private record QuestionChange(long quizId, long version, String title, Type type, boolean required,
            List<String> options) {
    }

    private record EditChange(long questionId, QuestionChange content) {
    }

    public record AddedQuestion(long id, long quizId, int questionNo, String title, Type type, boolean required,
            List<AddedOption> options, long version, Instant updatedAt) {
    }

    private record DeleteChange(long quizId, long questionId, long version) {
    }

    private record BasicsChange(long quizId, long version, String title, String description,
            LocalDate startDate, LocalDate endDate) {
    }

    public record EditedQuizBasics(long id, String title, String description, LocalDate startDate, LocalDate endDate,
            boolean published, long version, Instant updatedAt) {
    }

    private record CopyChange(long sourceQuizId) {
    }

    public record CopiedQuiz(long id, long sourceQuizId, String createdBy, String ownerAccount, boolean published,
            String status, long version, String shareCode, Instant createdAt) {
    }

    private record PublishChange(long quizId, long version) {
    }

    private record PurgeChange(long quizId, long version, String confirmTitle) {
    }

    public record PurgedQuiz(long id, Instant purgedAt) {
    }

    public record RestoredQuiz(long id, boolean published, long version, String shareCode, Instant updatedAt) {
    }

    public record TrashedQuiz(long id, boolean published, long version, String deletedBy, Instant deletedAt,
            Instant expiresAt) {
    }

    public record PublishedQuiz(long id, boolean published, long version, Instant updatedAt) {
    }

    public record UnpublishedQuiz(long id, boolean published, long version, Instant updatedAt) {
    }

    private record ReorderChange(long quizId, long version, List<Long> questionIds) {
    }

    public record ReorderedQuestions(long quizId, List<QuestionPosition> questions, long version, Instant updatedAt) {
    }

    public record QuestionPosition(long id, int questionNo) {
    }

    public record DeletedQuestion(long id, long quizId, long version, Instant updatedAt) {
    }

    public record AddedOption(long id, int optionNo, String text) {
    }

    public enum Type {
        SINGLE, MULTIPLE, TEXT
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
