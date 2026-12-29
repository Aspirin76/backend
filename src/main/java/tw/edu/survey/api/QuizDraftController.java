package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizDraftService;
import tw.edu.survey.service.QuizDraftService.Draft;

@RestController
class QuizDraftController {
    private final QuizDraftService drafts;

    QuizDraftController(QuizDraftService drafts) {
        this.drafts = drafts;
    }

    @GetMapping(value = "/api/admin/quizzes/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Draft>> get(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable("id") long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得問卷草稿", drafts.find(principal.account(), id)));
    }

    @ExceptionHandler(QuizDraftService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizDraftService.Rejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }
}
