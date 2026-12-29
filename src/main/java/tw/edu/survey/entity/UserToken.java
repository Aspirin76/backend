package tw.edu.survey.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "user_token")
public class UserToken {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "user_account", nullable = false, length = 50)
    private String userAccount;

    @Column(name = "purpose", nullable = false, length = 24)
    private String purpose;

    @JdbcTypeCode(SqlTypes.BINARY)
    @Column(name = "token_hash", nullable = false, length = 32, columnDefinition = "binary(32)")
    private byte[] tokenHash;

    @Column(name = "target_email", nullable = false, length = 100)
    private String targetEmail;

    @Column(name = "created_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime createdAt;

    @Column(name = "expires_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime expiresAt;

    @Column(name = "used_at", columnDefinition = "datetime(3)")
    private LocalDateTime usedAt;

    @Column(name = "revoked_at", columnDefinition = "datetime(3)")
    private LocalDateTime revokedAt;
}
