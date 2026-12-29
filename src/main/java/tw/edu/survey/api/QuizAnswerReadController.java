package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizAnswerReadService;
import tw.edu.survey.service.QuizAnswerReadService.AnswerForm;

@RestController
class QuizAnswerReadController {
    private final QuizAnswerReadService forms;

    QuizAnswerReadController(QuizAnswerReadService forms) {
        this.forms = forms;
    }

    @GetMapping(value = "/api/quizzes", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<? extends ApiResponse<?>> list(@AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam(name = "page", defaultValue = "1") int page) {
        if (page < 1) {
            return invalidPage();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得可填答問卷清單", forms.list(principal.account(), page)));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidPage() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure("頁碼須為大於或等於 1 的整數"));
    }

    @GetMapping(value = "/api/quizzes/{shareCode}/form", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<AnswerForm>> get(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("shareCode") String shareCode) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得填答問卷", forms.find(principal.account(), shareCode)));
    }

    @ExceptionHandler(QuizAnswerReadService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizAnswerReadService.Rejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }
}
