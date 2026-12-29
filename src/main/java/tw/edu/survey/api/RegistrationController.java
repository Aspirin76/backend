package tw.edu.survey.api;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.service.QuizUserRegistrationService;
import tw.edu.survey.service.EmailVerificationService;
import tw.edu.survey.service.EmailVerificationService.Delivery;
import tw.edu.survey.service.RegistrationRejectedException;

@RestController
@RequestMapping("/api")
public class RegistrationController {
    private final QuizUserRegistrationService registrationService;
    private final EmailVerificationService emailVerification;

    public RegistrationController(QuizUserRegistrationService registrationService, EmailVerificationService emailVerification) {
        this.registrationService = registrationService;
        this.emailVerification = emailVerification;
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RegistrationResponse>> register(@Valid @RequestBody RegisterRequest request) {
        var member = registrationService.register(request.account(), request.password(), request.name(),
                request.phone(), request.email(), request.birthDate());
        var delivery = emailVerification.sendToNewMember(member.account());
        var data = new RegistrationResponse(member.account(), member.role(), member.emailVerified(), delivery);
        String message = delivery == Delivery.SENT
                ? "註冊成功，請至信箱完成驗證"
                : "註冊成功，目前未能寄出驗證信，可稍後重寄";
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(message, data));
    }

    @ExceptionHandler(RegistrationRejectedException.class)
    ResponseEntity<ApiResponse<Void>> rejected(RegistrationRejectedException exception) {
        return switch (exception.reason()) {
            case INVALID_ACCOUNT -> failure(HttpStatus.BAD_REQUEST, "帳號須為 4～50 個英文字母、數字或底線");
            case INVALID_PASSWORD_FORMAT -> failure(HttpStatus.BAD_REQUEST, "密碼須為 8～16 碼，且須包含英文字母和數字");
            case INVALID_BIRTH_DATE -> failure(HttpStatus.BAD_REQUEST, "請提供有效且不晚於今天的出生日期");
            case DUPLICATE_ACCOUNT_OR_EMAIL -> failure(HttpStatus.CONFLICT, "帳號或 Email 已被使用");
        };
    }

    @ExceptionHandler({ MethodArgumentNotValidException.class, HttpMessageNotReadableException.class })
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return failure(HttpStatus.BAD_REQUEST, "請檢查註冊欄位的格式與長度");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(message));
    }

    public record RegistrationResponse(String account, String role, boolean emailVerified, Delivery verificationDelivery) {
    }
}
