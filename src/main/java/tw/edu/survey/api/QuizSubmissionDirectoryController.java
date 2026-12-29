package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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
import tw.edu.survey.service.QuizManagementAccess;
import tw.edu.survey.service.QuizSubmissionDirectoryService;

@RestController
class QuizSubmissionDirectoryController {
    private final QuizSubmissionDirectoryService directory;

    QuizSubmissionDirectoryController(QuizSubmissionDirectoryService directory) {
        this.directory = directory;
    }

    @GetMapping(value = "/api/me/submissions", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<? extends ApiResponse<?>> listOwn(@AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam(name = "page", defaultValue = "1") int page) {
        if (page < 1) {
            return badRequest("頁碼須為大於或等於 1 的整數");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得本人的填答紀錄清單", directory.listOwn(principal.account(), page)));
    }

    @GetMapping(value = "/api/admin/quizzes/{id}/submissions", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<? extends ApiResponse<?>> list(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @RequestParam(name = "page", defaultValue = "1") int page) {
        if (page < 1) {
            return badRequest("頁碼須為大於或等於 1 的整數");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得問卷填答紀錄清單", directory.list(principal.account(), id, page)));
    }

    @GetMapping(value = "/api/admin/quizzes/{id}/submissions/{submissionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<? extends ApiResponse<?>> detail(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @PathVariable("submissionId") long submissionId) {
        var result = directory.findDetail(principal.account(), id, submissionId);
        if (result.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore())
                    .body(ApiResponse.failure("找不到此問卷的填答紀錄"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得問卷填答紀錄明細", result.get()));
    }

    @ExceptionHandler(QuizManagementAccess.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizManagementAccess.Rejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return badRequest(switch (exception.getName()) {
            case "page" -> "頁碼須為大於或等於 1 的整數";
            case "submissionId" -> "填答紀錄 ID 格式錯誤";
            default -> "問卷 ID 格式錯誤";
        });
    }

    private static ResponseEntity<ApiResponse<Void>> badRequest(String message) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(ApiResponse.failure(message));
    }
}
