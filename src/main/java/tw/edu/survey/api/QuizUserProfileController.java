package tw.edu.survey.api;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.security.JwtPrincipal;
import tw.edu.survey.service.QuizUserProfileService;
import tw.edu.survey.service.QuizUserProfileService.Profile;
import tw.edu.survey.service.QuizUserProfileService.ProfileDetails;

@RestController
class QuizUserProfileController {
    private final QuizUserProfileService profiles;

    QuizUserProfileController(QuizUserProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping(value = "/api/me/profile", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<ProfileDetails>> get(@AuthenticationPrincipal JwtPrincipal identity) {
        var profile = profiles.read(identity.account(), identity.authVersion(), identity.tokenId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已取得個人資料", profile));
    }

    @PatchMapping(value = "/api/me/profile", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<Profile>> update(@AuthenticationPrincipal JwtPrincipal identity,
            @Valid @RequestBody UpdateProfileRequest request) {
        var profile = profiles.update(identity.account(), request.name(), request.phone(), request.birthDate());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已更新個人資料", profile));
    }

    @ExceptionHandler(QuizUserProfileService.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(QuizUserProfileService.Rejected exception) {
        return failure(exception.status(), exception.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return failure(HttpStatus.BAD_REQUEST, "請檢查姓名、手機及出生日期格式");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(HttpStatus status, String message) {
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
        if (status == HttpStatus.UNAUTHORIZED) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return response.body(ApiResponse.failure(message));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record UpdateProfileRequest(@Size(max = RegisterRequest.MAX_NAME_LENGTH) String name,
            @Pattern(regexp = RegisterRequest.PHONE_PATTERN) String phone, LocalDate birthDate) {
        UpdateProfileRequest {
            name = name == null ? null : name.strip();
            phone = phone == null ? null : phone.strip();
        }
    }
}
