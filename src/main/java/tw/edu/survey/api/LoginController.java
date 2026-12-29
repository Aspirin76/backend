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

import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.LoginRejectedException;
import tw.edu.survey.service.QuizUserService;

@RestController
@RequestMapping("/api")
public class LoginController {
    private final QuizUserService quizUserService;
    private final JwtIssuer jwtIssuer;

    public LoginController(QuizUserService quizUserService, JwtIssuer jwtIssuer) {
        this.quizUserService = quizUserService;
        this.jwtIssuer = jwtIssuer;
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<LoginResponse>> login(@Valid @RequestBody LoginRequest request) {
        var identity = quizUserService.authenticate(request.account(), request.password());
        var token = jwtIssuer.issue(identity);
        var data = new LoginResponse(token.value(), "Bearer", token.expiresIn(), identity.account(), identity.role());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("登入成功", data));
    }

    @ExceptionHandler(LoginRejectedException.class)
    ResponseEntity<ApiResponse<Void>> rejected(LoginRejectedException exception) {
        return switch (exception.reason()) {
            case INVALID_CREDENTIALS -> failure(HttpStatus.UNAUTHORIZED, "帳號或密碼錯誤");
            case EMAIL_NOT_VERIFIED -> failure(HttpStatus.FORBIDDEN, "請先完成信箱驗證");
            case ACCOUNT_SUSPENDED -> failure(HttpStatus.FORBIDDEN, "帳號已停權");
        };
    }

    @ExceptionHandler({ MethodArgumentNotValidException.class, HttpMessageNotReadableException.class })
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return failure(HttpStatus.BAD_REQUEST, "請提供有效的帳號和密碼");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(message));
    }
}
