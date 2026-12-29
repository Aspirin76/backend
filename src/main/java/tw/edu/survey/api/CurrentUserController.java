package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import tw.edu.survey.dao.JwtRevocationDao;
import tw.edu.survey.security.JwtPrincipal;

@RestController
class CurrentUserController {
    private final JwtRevocationDao revocations;

    CurrentUserController(JwtRevocationDao revocations) {
        this.revocations = revocations;
    }

    @PostMapping("/api/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal JwtPrincipal identity) {
        revocations.revoke(identity.tokenId(), identity.account(), identity.expiresAt());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping(value = "/api/me", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<CurrentUser>> currentUser(@AuthenticationPrincipal JwtPrincipal identity) {
        var data = new CurrentUser(identity.account(), identity.role());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("已登入", data));
    }

    record CurrentUser(String account, String role) {
    }
}
