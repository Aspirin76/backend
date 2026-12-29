package tw.edu.survey.api;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.MemberAdministrationService;
import tw.edu.survey.service.MemberAdministrationService.Demotion;
import tw.edu.survey.service.MemberAdministrationService.QuizReturn;
import tw.edu.survey.service.MemberAdministrationService.Restoration;
import tw.edu.survey.service.MemberAdministrationService.Suspension;

@RestController
class MemberAdministrationController {
    private static final String DEMOTION_PATH = "/api/super-admin/members/{account}/demote";

    private final MemberAdministrationService members;

    MemberAdministrationController(MemberAdministrationService members) {
        this.members = members;
    }

    @PostMapping(value = "/api/super-admin/members/{account}/suspend", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Suspension>> suspend(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("account") String account, @RequestBody(required = false) TakeoverRequest request) {
        String takeover = request == null ? null : request.takeoverAccount();
        var result = members.suspend(principal.account(), account, takeover);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已停權並完成問卷接管", result));
    }

    @PostMapping(value = DEMOTION_PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Demotion>> demote(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("account") String account, @RequestBody(required = false) TakeoverRequest request) {
        String takeover = request == null ? null : request.takeoverAccount();
        var result = members.demote(principal.account(), account, takeover);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已降級為一般會員並完成問卷接管", result));
    }

    @PostMapping(value = "/api/super-admin/members/{account}/unsuspend", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Restoration>> unsuspend(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("account") String account) {
        var result = members.restoreAccess(principal.account(), account);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已解除停權", result));
    }

    @PostMapping(value = "/api/super-admin/quizzes/{id}/return", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<QuizReturn>> returnQuiz(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") long id) {
        var result = members.returnQuiz(principal.account(), id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已交還問卷管理權", result));
    }

    @ExceptionHandler(MemberAdministrationService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(MemberAdministrationService.Rejected exception) {
        return switch (exception.reason()) {
            case INVALID_ACCOUNT -> failure(HttpStatus.BAD_REQUEST, "帳號格式不正確");
            case FORBIDDEN -> failure(HttpStatus.FORBIDDEN, "權限不足");
            case MEMBER_NOT_FOUND -> failure(HttpStatus.NOT_FOUND, "找不到會員");
            case ALREADY_SUSPENDED -> failure(HttpStatus.CONFLICT, "會員已停權");
            case NOT_SUSPENDED -> failure(HttpStatus.CONFLICT, "會員目前未停權");
            case NOT_ADMIN -> failure(HttpStatus.CONFLICT, "僅能將管理員降為一般會員");
            case QUIZ_NOT_FOUND -> failure(HttpStatus.NOT_FOUND, "找不到問卷");
            case QUIZ_NOT_RETURNABLE -> failure(HttpStatus.CONFLICT, "目前無法交還問卷，請重新查詢");
            case INELIGIBLE_RECIPIENT -> failure(HttpStatus.CONFLICT, "交還對象須已驗證、解除停權且具管理資格");
            case INVALID_TAKEOVER -> failure(HttpStatus.CONFLICT, "接管人須是另一名已驗證、未停權的超級管理員");
        };
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResponse<Void>> invalidRequest(HttpServletRequest request) {
        if (DEMOTION_PATH.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))) {
            return failure(HttpStatus.BAD_REQUEST, "請檢查降級請求格式");
        }
        return failure(HttpStatus.BAD_REQUEST, "請檢查停權請求格式");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ApiResponse.failure(message));
    }

    record TakeoverRequest(String takeoverAccount) {
    }
}
