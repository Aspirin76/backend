package tw.edu.survey.dao;

import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class QuizDirectoryDao {
    private static final String FILTER = """
            FROM quiz
            WHERE deleted_at IS NULL
              AND (:owner IS NULL OR owner_account = :owner)
            """;

    private static final String ANSWERABLE_FILTER = """
            FROM quiz q
            WHERE q.deleted_at IS NULL AND q.is_published = 1
              AND q.start_date <= :today AND q.end_date >= :today
              AND q.created_by <> :account AND q.owner_account <> :account
            """;

    private final NamedParameterJdbcTemplate jdbc;

    QuizDirectoryDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count(String owner) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) " + FILTER, parameters(owner), Long.class));
    }

    public List<QuizRow> findPage(String owner, int limit, long offset) {
        var params = parameters(owner).addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("""
                SELECT id, title, created_by, owner_account, start_date, end_date,
                       is_published, share_code, version, created_at, updated_at
                """ + FILTER + """
                ORDER BY updated_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """, params, (row, index) -> new QuizRow(row.getLong("id"), row.getString("title"),
                row.getString("created_by"), row.getString("owner_account"),
                row.getObject("start_date", LocalDate.class), row.getObject("end_date", LocalDate.class),
                row.getBoolean("is_published"), row.getString("share_code"), row.getLong("version"),
                row.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
    }

    public long countAnswerable(String account, LocalDate today) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) " + ANSWERABLE_FILTER,
                answerableParameters(account, today), Long.class));
    }

    public List<AnswerableQuizRow> findAnswerablePage(String account, LocalDate today, int limit, long offset) {
        var params = answerableParameters(account, today).addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("""
                SELECT q.id, q.title, q.description, q.start_date, q.end_date, q.share_code,
                       EXISTS (
                           SELECT 1 FROM quiz_submission s
                           WHERE s.quiz_id = q.id AND s.user_account = :account
                       ) AS has_submitted
                """ + ANSWERABLE_FILTER + """
                ORDER BY q.end_date ASC, q.id DESC
                LIMIT :limit OFFSET :offset
                """, params, (row, index) -> new AnswerableQuizRow(row.getLong("id"), row.getString("title"),
                row.getString("description"), row.getObject("start_date", LocalDate.class),
                row.getObject("end_date", LocalDate.class), row.getString("share_code"),
                row.getBoolean("has_submitted")));
    }

    private static MapSqlParameterSource answerableParameters(String account, LocalDate today) {
        return new MapSqlParameterSource("account", account).addValue("today", today);
    }

    public record AnswerableQuizRow(long id, String title, String description, LocalDate startDate,
            LocalDate endDate, String shareCode, boolean hasSubmitted) {
    }

    private static MapSqlParameterSource parameters(String owner) {
        return new MapSqlParameterSource().addValue("owner", owner, Types.VARCHAR);
    }

    public record QuizRow(long id, String title, String createdBy, String ownerAccount, LocalDate startDate,
            LocalDate endDate, boolean published, String shareCode, long version, Instant createdAt, Instant updatedAt) {
    }
}
