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
public class QuizTrashDirectoryDao {
    private static final String FILTER = """
            FROM quiz
            WHERE deleted_at IS NOT NULL
              AND (:owner IS NULL OR owner_account = :owner)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    QuizTrashDirectoryDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count(String owner) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) " + FILTER, parameters(owner), Long.class));
    }

    public List<TrashRow> findPage(String owner, int limit, long offset) {
        var params = parameters(owner).addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("""
                SELECT id, title, created_by, owner_account, deleted_at, version
                """ + FILTER + """
                ORDER BY deleted_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """, params, (row, index) -> new TrashRow(row.getLong("id"), row.getString("title"),
                row.getString("created_by"), row.getString("owner_account"), row.getLong("version"),
                row.getObject("deleted_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
    }

    private static MapSqlParameterSource parameters(String owner) {
        return new MapSqlParameterSource().addValue("owner", owner, Types.VARCHAR);
    }

    public record TrashRow(long id, String title, String createdBy, String ownerAccount, long version, Instant deletedAt) {
    }
}
