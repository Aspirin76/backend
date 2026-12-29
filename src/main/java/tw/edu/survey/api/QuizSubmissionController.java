package tw.edu.survey.api;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizSubmissionService;
import tw.edu.survey.service.QuizSubmissionService.Answer;
import tw.edu.survey.service.QuizSubmissionService.EditReceipt;
import tw.edu.survey.service.QuizSubmissionService.OwnSubmission;
import tw.edu.survey.service.QuizSubmissionService.Receipt;

@RestController
class QuizSubmissionController {
    private final QuizSubmissionService submissions;

    QuizSubmissionController(QuizSubmissionService submissions) {
        this.submissions = submissions;
    }

    @PostMapping(value = "/api/quizzes/{shareCode}/submissions", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Receipt>> submit(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("shareCode") String shareCode, @Valid @RequestBody SubmitQuizRequest request) {
        var receipt = submissions.submit(principal.account(), shareCode, request.operationId(),
                request.version(), request.answers());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已送出問卷", receipt));
    }

    @GetMapping(value = "/api/quizzes/{shareCode}/submissions/me", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<OwnSubmission>> getOwn(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("shareCode") String shareCode) {
        var submission = submissions.findOwn(principal.account(), shareCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得本人的填答紀錄", submission));
    }

    @PutMapping(value = "/api/quizzes/{shareCode}/submissions/me", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<EditReceipt>> editOwn(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("shareCode") String shareCode, @Valid @RequestBody EditSubmissionRequest request) {
        var receipt = submissions.editOwn(principal.account(), shareCode, request.operationId(),
                request.version(), request.submissionVersion(), request.answers());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已更新本人的填答紀錄", receipt));
    }

    @ExceptionHandler(QuizSubmissionService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizSubmissionService.Rejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure("請檢查操作編號、問卷版本與答案格式"));
    }

    record EditSubmissionRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version,
            @NotNull @PositiveOrZero Long submissionVersion, @NotNull @Size(max = 100) List<@NotNull @Valid Answer> answers) {
    }

    record SubmitQuizRequest(@NotNull UUID operationId, @NotNull @PositiveOrZero Long version,
            @NotNull @Size(max = 100) List<@NotNull @Valid Answer> answers) {
    }
}
