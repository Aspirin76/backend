package tw.edu.survey.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.service.EmailVerificationService;
import tw.edu.survey.service.PasswordPolicy;

@RestController
public class PasswordResetController {
    private final EmailVerificationService verification;
    private final TaskExecutor deliveryExecutor;

    public PasswordResetController(EmailVerificationService verification,
            @Qualifier("passwordResetDeliveryExecutor") TaskExecutor deliveryExecutor) {
        this.verification = verification;
        this.deliveryExecutor = deliveryExecutor;
    }

    @PostMapping(value = "/api/forgot-password", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        try {
            deliveryExecutor.execute(() -> verification.requestPasswordReset(request.email()));
        } catch (TaskRejectedException overload) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                    .body(ApiResponse.failure("目前無法處理重設申請，請稍後再試"));
        }
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("若信箱符合重設條件，將寄出驗證信", null));
    }

    @GetMapping(value = "/reset-password", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Resource> resetPage() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy",
                        "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                                + "base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
                .body(new ClassPathResource("verification/reset-password.html"));
    }

    @PostMapping(value = "/api/reset-password", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        if (!verification.resetPassword(request.token(), request.newPassword())) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.failure("重設連結無效、已到期或已使用"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("密碼已重設，請使用新密碼登入", null));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> badRequest() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure("請確認請求格式，密碼須為 8 至 16 碼英數混合"));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ForgotPasswordRequest(@NotBlank @Email @Size(max = 100) String email) {
        public ForgotPasswordRequest {
            email = email == null ? null : email.strip();
        }

        @Override
        public String toString() {
            return "ForgotPasswordRequest[redacted]";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResetPasswordRequest(
            @NotBlank @Size(max = 43) String token,
            @NotBlank @Pattern(regexp = PasswordPolicy.FORMAT) String newPassword) {
        @Override
        public String toString() {
            return "ResetPasswordRequest[redacted]";
        }
    }
}
