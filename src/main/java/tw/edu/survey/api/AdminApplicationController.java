package tw.edu.survey.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import org.hibernate.validator.constraints.CodePointLength;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerMapping;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.AdminApplicationService;
import tw.edu.survey.service.AdminApplicationService.ApplicationPage;
import tw.edu.survey.service.AdminApplicationService.Decision;
import tw.edu.survey.service.AdminApplicationService.Status;

@RestController
class AdminApplicationController {
    private static final String REVIEW_QUEUE = "/api/super-admin/admin-applications";
    private static final String REVIEW_PATH = REVIEW_QUEUE + "/{id}/review";

    private final AdminApplicationService applications;

    AdminApplicationController(AdminApplicationService applications) {
        this.applications = applications;
    }

    @PostMapping(value = "/api/admin-applications", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<ApplicationResponse>> submit(@AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody ApplicationRequest request) {
        long id = applications.submit(principal.account(), request.reason());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已送出管理員申請", new ApplicationResponse(id, "PENDING")));
    }

    @GetMapping(value = REVIEW_QUEUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<?>> list(@RequestParam(name = "status", defaultValue = "PENDING") Status status,
            @RequestParam(name = "page", defaultValue = "1") int page) {
        if (page < 1) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.failure("頁碼須為大於或等於 1 的整數"));
        }
        ApplicationPage data = applications.list(status, page);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得管理員申請清單", data));
    }

    @PostMapping(value = REVIEW_PATH, consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<ApplicationResponse>> review(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id, @Valid @RequestBody ReviewRequest request) {
        Decision decision = Decision.valueOf(request.decision());
        applications.review(id, principal.account(), decision, request.reviewNote());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已完成審核", new ApplicationResponse(id, decision.name())));
    }

    @ExceptionHandler(AdminApplicationService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(AdminApplicationService.Rejected exception) {
        return switch (exception.reason()) {
            case INELIGIBLE -> failure(HttpStatus.FORBIDDEN, "權限不足");
            case SELF_REVIEW -> failure(HttpStatus.FORBIDDEN, "不能審核自己的管理員申請");
            case ALREADY_PENDING -> failure(HttpStatus.CONFLICT, "已有待審的管理員申請");
            case NOTE_REQUIRED -> failure(HttpStatus.BAD_REQUEST, "拒絕申請時必須填寫原因");
            case NOT_FOUND -> failure(HttpStatus.NOT_FOUND, "找不到管理員申請");
            case ALREADY_REVIEWED -> failure(HttpStatus.CONFLICT, "申請已審核");
            case APPLICANT_INELIGIBLE -> failure(HttpStatus.CONFLICT, "申請人目前不符合申請資格");
        };
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest(HttpServletRequest request) {
        String message = REVIEW_PATH.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))
                ? "請提供有效的審核結果，審核備註最多 500 字"
                : "請填寫申請原因，最多 500 字";
        return failure(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        String message = switch (exception.getName()) {
            case "status" -> "狀態須為 PENDING、APPROVED 或 REJECTED";
            case "page" -> "頁碼須為大於或等於 1 的整數";
            default -> "申請編號格式不正確";
        };
        return failure(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(message));
    }

    record ApplicationRequest(@NotBlank @CodePointLength(max = 500) String reason) {
    }

    record ReviewRequest(@NotBlank @Pattern(regexp = "APPROVED|REJECTED") String decision,
            @CodePointLength(max = 500) String reviewNote) {
    }

    record ApplicationResponse(long id, String status) {
    }
}
