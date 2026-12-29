package tw.edu.survey.dao;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class EmailVerificationDao {
    private final JdbcTemplate jdbc;

    public EmailVerificationDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Member> lockMember(String account) {
        return jdbc.query("""
                SELECT account, email, is_verified, is_suspended
                FROM quiz_user WHERE account = ? FOR UPDATE
                """, (row, number) -> new Member(row.getString("account"), row.getString("email"),
                        row.getBoolean("is_verified"), row.getBoolean("is_suspended")), account)
                .stream().findFirst();
    }

    public Optional<Member> findMemberByEmail(String email) {
        return jdbc.query("""
                SELECT account, email, is_verified, is_suspended
                FROM quiz_user WHERE email = ?
                """, (row, number) -> new Member(row.getString("account"), row.getString("email"),
                        row.getBoolean("is_verified"), row.getBoolean("is_suspended")), email)
                .stream().findFirst();
    }

    public boolean emailInUse(String email) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM quiz_user WHERE email = ?)", Boolean.class, email));
    }

    public boolean hasRecentToken(String account, Purpose purpose, LocalDateTime cutoff) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM user_token
                    WHERE user_account = ? AND purpose = ? AND created_at > ?
                )
                """, Boolean.class, account, purpose.name(), cutoff));
    }

    public long addToken(String account, Purpose purpose, String email, byte[] hash, LocalDateTime now,
            LocalDateTime expiresAt) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO user_token (user_account, purpose, token_hash, target_email, created_at, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, account);
            statement.setString(2, purpose.name());
            statement.setBytes(3, hash);
            statement.setString(4, email);
            statement.setObject(5, now);
            statement.setObject(6, expiresAt);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    public Optional<String> findAccountForToken(byte[] hash) {
        return jdbc.query("""
                SELECT user_account FROM user_token
                WHERE token_hash = ?
                """, (row, number) -> row.getString("user_account"), hash).stream().findFirst();
    }

    public Optional<Token> lockToken(byte[] hash) {
        return jdbc.query("""
                SELECT id, user_account, target_email, purpose, created_at, expires_at, used_at, revoked_at
                FROM user_token WHERE token_hash = ? FOR UPDATE
                """, (row, number) -> new Token(row.getLong("id"), row.getString("user_account"),
                        Purpose.valueOf(row.getString("purpose")),
                        row.getString("target_email"), row.getObject("created_at", LocalDateTime.class),
                        row.getObject("expires_at", LocalDateTime.class),
                        row.getObject("used_at", LocalDateTime.class), row.getObject("revoked_at", LocalDateTime.class)),
                hash).stream().findFirst();
    }

    public void finishDelivery(String account, Purpose purpose, long tokenId, boolean accepted, LocalDateTime now) {
        if (accepted) {
            jdbc.update("""
                    UPDATE user_token SET revoked_at = ?
                    WHERE user_account = ? AND purpose = ? AND id < ?
                      AND used_at IS NULL AND revoked_at IS NULL
                    """, now, account, purpose.name(), tokenId);
        } else {
            jdbc.update("""
                    UPDATE user_token SET revoked_at = ?
                    WHERE id = ? AND purpose = ? AND used_at IS NULL AND revoked_at IS NULL
                    """, now, tokenId, purpose.name());
        }
    }

    public void confirm(String account, long tokenId, LocalDateTime now) {
        jdbc.update("UPDATE user_token SET used_at = ? WHERE id = ?", now, tokenId);
        jdbc.update("UPDATE quiz_user SET is_verified = 1, updated_at = ? WHERE account = ?", now, account);
        jdbc.update("""
                UPDATE user_token SET revoked_at = ?
                WHERE user_account = ? AND purpose = 'VERIFY_EMAIL' AND used_at IS NULL AND revoked_at IS NULL
                """, now, account);
    }

    public void confirmChange(String account, Token token, LocalDateTime now) {
        jdbc.update("UPDATE quiz_user SET email = ?, updated_at = ? WHERE account = ?", token.email(), now, account);
        jdbc.update("UPDATE user_token SET used_at = ? WHERE id = ?", now, token.id());
        revokeOutstanding(account, now);
    }

    public void resetPassword(String account, long tokenId, String passwordHash, LocalDateTime now) {
        jdbc.update("UPDATE user_token SET used_at = ? WHERE id = ?", now, tokenId);
        changePassword(account, passwordHash, now);
    }

    public void changePassword(String account, String passwordHash, LocalDateTime now) {
        jdbc.update("""
                UPDATE quiz_user SET password = ?, auth_version = auth_version + 1, updated_at = ?
                WHERE account = ?
                """, passwordHash, now, account);
        revokeOutstanding(account, now);
    }

    private void revokeOutstanding(String account, LocalDateTime now) {
        jdbc.update("""
                UPDATE user_token SET revoked_at = ?
                WHERE user_account = ? AND used_at IS NULL AND revoked_at IS NULL
                """, now, account);
    }

    public enum Purpose {
        VERIFY_EMAIL, CHANGE_EMAIL, RESET_PASSWORD
    }

    public record Member(String account, String email, boolean verified, boolean suspended) {
    }

    public record Token(long id, String account, Purpose purpose, String email, LocalDateTime createdAt,
            LocalDateTime expiresAt, LocalDateTime usedAt, LocalDateTime revokedAt) {
    }
}
