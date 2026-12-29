package tw.edu.survey.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizQuestionService;
import tw.edu.survey.service.QuizQuestionService.AddedQuestion;
import tw.edu.survey.service.QuizQuestionService.CopiedQuiz;
import tw.edu.survey.service.QuizQuestionService.DeletedQuestion;
import tw.edu.survey.service.QuizQuestionService.EditedQuizBasics;
import tw.edu.survey.service.QuizQuestionService.PublishedQuiz;
import tw.edu.survey.service.QuizQuestionService.PurgedQuiz;
import tw.edu.survey.service.QuizQuestionService.ReorderedQuestions;
import tw.edu.survey.service.QuizQuestionService.RestoredQuiz;
import tw.edu.survey.service.QuizQuestionService.TrashedQuiz;
import tw.edu.survey.service.QuizQuestionService.Type;
import tw.edu.survey.service.QuizQuestionService.UnpublishedQuiz;

@RestController
class QuizQuestionController {
    private final QuizQuestionService questions;

    QuizQuestionController(QuizQuestionService questions) {
        this.questions = questions;
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/questions", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<AddedQuestion>> add(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody QuestionRequest request) {
        var result = questions.add(principal.account(), id, request.operationId(), request.version(), request.title(),
                Type.valueOf(request.type()), Boolean.TRUE.equals(request.required()), request.options());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已新增草稿題目", result));
    }

    @PutMapping(value = "/api/admin/quizzes/{id}/questions/{questionId}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<AddedQuestion>> edit(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @PathVariable("questionId") long questionId,
            @Valid @RequestBody QuestionRequest request) {
        var result = questions.edit(principal.account(), id, questionId, request.operationId(), request.version(),
                request.title(), Type.valueOf(request.type()), Boolean.TRUE.equals(request.required()), request.options());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已更新草稿題目", result));
    }

    @PutMapping(value = "/api/admin/quizzes/{id}/questions/order", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<ReorderedQuestions>> reorder(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody ReorderQuestionsRequest request) {
        var result = questions.reorder(principal.account(), id, request.operationId(), request.version(),
                request.questionIds());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已更新草稿題目順序", result));
    }

    @DeleteMapping(value = "/api/admin/quizzes/{id}/questions/{questionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<DeletedQuestion>> delete(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @PathVariable("questionId") long questionId,
            @RequestParam("operationId") UUID operationId, @RequestParam("version") long version) {
        var result = questions.delete(principal.account(), id, questionId, operationId, version);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已刪除草稿題目", result));
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/publish", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<PublishedQuiz>> publish(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody PublishQuizRequest request) {
        var result = questions.publish(principal.account(), id, request.operationId(), request.version());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已發布問卷", result));
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/unpublish", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<UnpublishedQuiz>> unpublish(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody PublishQuizRequest request) {
        var result = questions.unpublish(principal.account(), id, request.operationId(), request.version());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取消發布問卷", result));
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/trash", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<TrashedQuiz>> moveToTrash(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody PublishQuizRequest request) {
        var result = questions.moveToTrash(principal.account(), id, request.operationId(), request.version());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已將問卷移入垃圾桶", result));
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/restore", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<RestoredQuiz>> restoreFromTrash(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody PublishQuizRequest request) {
        var result = questions.restoreFromTrash(principal.account(), id, request.operationId(), request.version());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已將問卷還原為草稿", result));
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/purge", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<PurgedQuiz>> purgeFromTrash(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody PurgeQuizRequest request) {
        var result = questions.purgeFromTrash(principal.account(), id, request.operationId(),
                request.version(), request.confirmTitle());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已永久刪除問卷", result));
    }

    @PatchMapping(value = "/api/admin/quizzes/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<EditedQuizBasics>> editBasics(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody EditQuizBasicsRequest request) {
        var result = questions.editBasics(principal.account(), id, request.operationId(), request.version(),
                request.title(), request.description(), request.startDate(), request.endDate());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已更新問卷基本資料", result));
    }

    @PostMapping(value = "/api/admin/quizzes/{id}/copy", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<CopiedQuiz>> copy(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody CopyQuizRequest request) {
        var result = questions.copy(principal.account(), id, request.operationId());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已複製問卷草稿", result));
    }

    @ExceptionHandler(QuizQuestionService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizQuestionService.Rejected exception) {
        return failure(exception.status(), exception.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return failure(HttpStatus.BAD_REQUEST, "請檢查問卷或題目資料、操作編號與問卷版本");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ApiResponse.failure(message));
    }

    record PurgeQuizRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version,
            @NotBlank @CodePointLength(max = 200) String confirmTitle) {
    }

    record EditQuizBasicsRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version,
            @CodePointLength(max = 200) String title, String description, LocalDate startDate, LocalDate endDate) {
    }

    record CopyQuizRequest(@NotNull UUID operationId) {
    }

    record PublishQuizRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version) {
    }

    record ReorderQuestionsRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version,
            @NotNull @Size(min = 1, max = 100) List<@NotNull @Positive Long> questionIds) {
    }

    record QuestionRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version,
            @NotBlank @CodePointLength(max = 255) String title,
            @NotBlank @Pattern(regexp = "SINGLE|MULTIPLE|TEXT") String type,
            Boolean required, @Size(max = 30) List<@NotBlank @CodePointLength(max = 255) String> options) {
    }
}
