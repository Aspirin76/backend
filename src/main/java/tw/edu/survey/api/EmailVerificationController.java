package tw.edu.survey.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.EmailVerificationService;
import tw.edu.survey.service.EmailVerificationService.Delivery;
import tw.edu.survey.service.EmailVerificationService.Verification;

@RestController
public class EmailVerificationController {
    private final EmailVerificationService verification;

    public EmailVerificationController(EmailVerificationService verification) {
        this.verification = verification;
    }

    @GetMapping(value = "/verify-email", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Resource> page() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy",
                        "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                                + "base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
                .body(new ClassPathResource("verification/verify-email.html"));
    }

    @PostMapping(value = "/api/verify", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> verify(@Valid @RequestBody VerifyRequest request) {
        var result = verification.verify(request.token());
        if (result == Verification.INVALID) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.failure("驗證連結無效、已到期或已使用"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(result == Verification.EMAIL_CHANGED ? "更換信箱完成" : "信箱驗證完成，可以登入", null));
    }

    @PostMapping(value = "/api/resend-verification", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> resend(@Valid @RequestBody LoginRequest request) {
        verification.resend(request.account(), request.password());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("若帳號符合重寄條件，將寄出新的驗證信", null));
    }

    @PostMapping(value = "/api/me/email-change", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<EmailChangeResponse>> requestChange(@AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody EmailChangeRequest request) {
        var delivery = verification.requestEmailChange(principal.account(), request.newEmail());
        String message = delivery == Delivery.SENT ? "已寄出新信箱驗證信" : "暫時無法寄出驗證信";
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(message, new EmailChangeResponse(delivery)));
    }

    @ExceptionHandler(EmailVerificationService.ChangeRejected.class)
    ResponseEntity<ApiResponse<Void>> changeRejected(EmailVerificationService.ChangeRejected exception) {
        return ResponseEntity.status(exception.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(exception.getMessage()));
    }

    @ExceptionHandler({ MethodArgumentNotValidException.class, HttpMessageNotReadableException.class })
    ResponseEntity<ApiResponse<Void>> badRequest() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure("請確認請求格式與欄位"));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EmailChangeRequest(@NotBlank @Email @Size(max = 100) String newEmail) {
        public EmailChangeRequest {
            newEmail = newEmail == null ? null : newEmail.strip();
        }

        @Override
        public String toString() {
            return "EmailChangeRequest[redacted]";
        }
    }

    public record EmailChangeResponse(Delivery verificationDelivery) {
    }

    public record VerifyRequest(@NotBlank @Size(max = 43) String token) {
        @Override
        public String toString() {
            return "VerifyRequest[redacted]";
        }
    }
}
