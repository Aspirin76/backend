package tw.edu.survey.api;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RoleAccessController {

    @GetMapping({"/api/admin/access", "/api/super-admin/access"})
    ResponseEntity<Void> checkAccess() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
