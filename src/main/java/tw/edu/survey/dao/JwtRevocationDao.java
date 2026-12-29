package tw.edu.survey.dao;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JwtRevocationDao {
    private final JdbcTemplate jdbc;

    public JwtRevocationDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int deleteExpired(Instant cutoff) {
        return jdbc.update("DELETE FROM jwt_revocation WHERE expires_at <= ?",
                LocalDateTime.ofInstant(cutoff, ZoneOffset.UTC));
    }

    @Transactional
    public void revoke(String tokenId, String account, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO jwt_revocation (jti, user_account, revoked_at, expires_at)
                VALUES (?, ?, UTC_TIMESTAMP(3), ?)
                ON DUPLICATE KEY UPDATE revoked_at = revoked_at
                """, tokenId, account, LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
    }
}
