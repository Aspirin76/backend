package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizManagementAccess;
import tw.edu.survey.service.QuizTrashDirectoryService;

@RestController
class QuizTrashDirectoryController {
    private final QuizTrashDirectoryService directory;

    QuizTrashDirectoryController(QuizTrashDirectoryService directory) {
        this.directory = directory;
    }

    @GetMapping(value = "/api/admin/quizzes/trash", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<? extends ApiResponse<?>> list(@AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam(name = "page", defaultValue = "1") int page) {
        if (page < 1) {
            return invalidPage();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得垃圾桶問卷清單", directory.list(principal.account(), page)));
    }

    @ExceptionHandler(QuizManagementAccess.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizManagementAccess.Rejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidPage() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure("頁碼須為大於或等於 1 的整數"));
    }
}
