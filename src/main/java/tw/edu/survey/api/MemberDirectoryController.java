package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import tw.edu.survey.service.MemberDirectoryService;
import tw.edu.survey.service.MemberDirectoryService.Role;

@RestController
class MemberDirectoryController {
    private final MemberDirectoryService members;

    MemberDirectoryController(MemberDirectoryService members) {
        this.members = members;
    }

    @GetMapping(value = "/api/super-admin/members", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<? extends ApiResponse<?>> list(@RequestParam(name = "role", required = false) Role role,
            @RequestParam(name = "suspended", required = false) Boolean suspended,
            @RequestParam(name = "page", defaultValue = "1") int page) {
        if (page < 1) {
            return invalid("頁碼須為大於或等於 1 的整數");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得會員清單", members.list(role, suspended, page)));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        String message = switch (exception.getName()) {
            case "role" -> "角色須為 MEMBER、ADMIN 或 SUPER_ADMIN";
            case "suspended" -> "停權狀態須為 true 或 false";
            default -> "頁碼須為大於或等於 1 的整數";
        };
        return invalid(message);
    }

    private static ResponseEntity<ApiResponse<Void>> invalid(String message) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(ApiResponse.failure(message));
    }
}
