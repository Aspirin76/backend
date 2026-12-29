package tw.edu.survey.api;

import java.nio.charset.StandardCharsets;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizManagementAccess;
import tw.edu.survey.service.QuizSubmissionExportService;

@RestController
class QuizSubmissionExportController {
    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);
    private final QuizSubmissionExportService exports;

    QuizSubmissionExportController(QuizSubmissionExportService exports) {
        this.exports = exports;
    }

    @GetMapping("/api/admin/quizzes/{id}/submissions.csv")
    ResponseEntity<byte[]> export(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable("id") long id) {
        byte[] csv = exports.export(principal.account(), id);
        var attachment = ContentDisposition.attachment().filename("quiz-" + id + "-submissions.csv").build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(CSV).header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString()).body(csv);
    }

    @ExceptionHandler(QuizManagementAccess.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizManagementAccess.Rejected exception) {
        return failure(exception.status(), exception.getMessage());
    }

    @ExceptionHandler(QuizSubmissionExportService.InTrash.class)
    ResponseEntity<ApiResponse<Void>> inTrash(QuizSubmissionExportService.InTrash exception) {
        return failure(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidId() {
        return failure(HttpStatus.BAD_REQUEST, "問卷 ID 格式錯誤");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(ApiResponse.failure(message));
    }
}
