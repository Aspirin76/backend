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
import tw.edu.survey.service.QuizManagementAccess;
import tw.edu.survey.service.QuizStatisticsService;
import tw.edu.survey.service.QuizStatisticsService.Statistics;

@RestController
class QuizStatisticsController {
    private final QuizStatisticsService statistics;

    QuizStatisticsController(QuizStatisticsService statistics) {
        this.statistics = statistics;
    }

    @GetMapping(value = "/api/admin/quizzes/{id}/statistics", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Statistics>> get(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得問卷統計", statistics.find(principal.account(), id)));
    }

    @ExceptionHandler(QuizManagementAccess.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizManagementAccess.Rejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }
}
