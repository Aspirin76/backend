package tw.edu.survey.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "jwt_revocation")
public class JwtRevocation {
    @Id
    @Column(name = "jti", nullable = false, length = 36, columnDefinition = "char(36)")
    private String jti;

    @Column(name = "user_account", nullable = false, length = 50)
    private String userAccount;

    @Column(name = "revoked_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime revokedAt;

    @Column(name = "expires_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime expiresAt;
}
