package tw.edu.survey.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizUserPasswordService;

@RestController
class QuizUserPasswordController {
    private final QuizUserPasswordService passwords;

    QuizUserPasswordController(QuizUserPasswordService passwords) {
        this.passwords = passwords;
    }

    @PatchMapping(value = "/api/me/password", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Void>> change(@AuthenticationPrincipal JwtPrincipal identity,
            @Valid @RequestBody ChangePasswordRequest request) {
        var result = passwords.change(identity.account(), identity.authVersion(), request.currentPassword(),
                request.newPassword());
        return switch (result) {
            case CHANGED -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.success("密碼已修改，請重新登入", null));
            case SESSION_EXPIRED -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .body(ApiResponse.failure("請重新登入"));
            case WRONG_PASSWORD -> badRequest("原密碼不正確");
            case INVALID_NEW_PASSWORD -> badRequest("新密碼須為 8 至 16 碼英數混合");
        };
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return badRequest("請提供原密碼和新密碼，新密碼須為 8 至 16 碼英數混合");
    }

    private static ResponseEntity<ApiResponse<Void>> badRequest(String message) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(ApiResponse.failure(message));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ChangePasswordRequest(@NotEmpty @Size(max = 1024) String currentPassword,
            @NotEmpty @Size(max = 16) String newPassword) {
        @Override
        public String toString() {
            return "ChangePasswordRequest[redacted]";
        }
    }
}
