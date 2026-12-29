package tw.edu.survey.dao;

import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MemberDirectoryDao {
    private static final String FILTER = """
            FROM quiz_user
            WHERE (:role IS NULL OR role = :role)
              AND (:suspended IS NULL OR is_suspended = :suspended)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public MemberDirectoryDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count(String role, Boolean suspended) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) " + FILTER,
                parameters(role, suspended), Long.class));
    }

    public List<MemberSummary> findPage(String role, Boolean suspended, int limit, long offset) {
        var params = parameters(role, suspended).addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("""
                SELECT account, name, role, is_verified, is_suspended, created_at, updated_at
                """ + FILTER + """
                ORDER BY account
                LIMIT :limit OFFSET :offset
                """, params, (row, index) -> new MemberSummary(row.getString("account"), row.getString("name"),
                row.getString("role"), row.getBoolean("is_verified"), row.getBoolean("is_suspended"),
                row.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
    }

    private static MapSqlParameterSource parameters(String role, Boolean suspended) {
        return new MapSqlParameterSource().addValue("role", role, Types.VARCHAR)
                .addValue("suspended", suspended, Types.BOOLEAN);
    }

    public record MemberSummary(String account, String name, String role, boolean verified, boolean suspended,
            Instant createdAt, Instant updatedAt) {
    }
}
