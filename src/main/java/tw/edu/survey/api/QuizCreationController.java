package tw.edu.survey.api;

import java.time.LocalDate;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizCreationService;
import tw.edu.survey.service.QuizCreationService.CreatedQuiz;

@RestController
class QuizCreationController {
    private final QuizCreationService quizzes;

    QuizCreationController(QuizCreationService quizzes) {
        this.quizzes = quizzes;
    }

    @PostMapping(value = "/api/admin/quizzes", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<CreatedQuiz>> create(@AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody CreateQuizRequest request) {
        var draft = quizzes.create(principal.account(), request.operationId(), request.title(), request.description(),
                request.startDate(), request.endDate());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已建立問卷草稿", draft));
    }

    @ExceptionHandler(QuizCreationService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizCreationService.Rejected exception) {
        return switch (exception.reason()) {
            case FORBIDDEN -> failure(HttpStatus.FORBIDDEN, "權限不足");
            case INVALID_DATES -> failure(HttpStatus.BAD_REQUEST, "請提供有效日期，且結束日期不得早於開始日期");
            case DESCRIPTION_TOO_LONG -> failure(HttpStatus.BAD_REQUEST, "問卷說明過長");
            case OPERATION_CONFLICT -> failure(HttpStatus.CONFLICT, "此操作編號已用於其他請求");
        };
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return failure(HttpStatus.BAD_REQUEST, "請檢查操作編號、問卷標題、說明與日期");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ApiResponse.failure(message));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CreateQuizRequest(@NotNull UUID operationId, @NotBlank @CodePointLength(max = 200) String title,
            @NotBlank String description, @NotNull LocalDate startDate, @NotNull LocalDate endDate) {
    }
}
