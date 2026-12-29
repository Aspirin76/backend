package tw.edu.survey.dao;

import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class AdminApplicationDao {
    private final JdbcTemplate jdbc;

    public AdminApplicationDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long countByStatus(String status) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_application WHERE status = ?", Long.class, status));
    }

    public List<ApplicationSummary> findPage(String status, int limit, long offset) {
        return jdbc.query("""
                SELECT id, applicant_account, reason, status, applied_at, reviewed_by, reviewed_at, review_note
                FROM admin_application
                WHERE status = ?
                ORDER BY applied_at, id
                LIMIT ? OFFSET ?
                """, (row, index) -> {
            var reviewedAt = row.getObject("reviewed_at", LocalDateTime.class);
            return new ApplicationSummary(row.getLong("id"), row.getString("applicant_account"),
                    row.getString("reason"), row.getString("status"),
                    row.getObject("applied_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                    row.getString("reviewed_by"), reviewedAt == null ? null : reviewedAt.toInstant(ZoneOffset.UTC),
                    row.getString("review_note"));
        }, status, limit, offset);
    }

    public record ApplicationSummary(long id, String applicantAccount, String reason, String status, Instant appliedAt,
            String reviewedBy, Instant reviewedAt, String reviewNote) {
    }

    public Optional<String> findApplicant(long id) {
        return jdbc.query("SELECT applicant_account FROM admin_application WHERE id = ?",
                (row, index) -> row.getString("applicant_account"), id).stream().findFirst();
    }

    public boolean reviewPending(long id, String reviewer, String status, String note) {
        return jdbc.update("""
                UPDATE admin_application
                SET status = ?, reviewed_by = ?, reviewed_at = UTC_TIMESTAMP(3), review_note = ?
                WHERE id = ? AND status = 'PENDING'
                """, status, reviewer, note, id) == 1;
    }

    public long insertPending(String account, String reason) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO admin_application (applicant_account, reason, status, applied_at)
                    VALUES (?, ?, 'PENDING', UTC_TIMESTAMP(3))
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, account);
            statement.setString(2, reason);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
}
