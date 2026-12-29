package tw.edu.survey.dao;

import java.time.LocalDateTime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class QuizPurgeReceiptDao {
    private final JdbcTemplate jdbc;

    QuizPurgeReceiptDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(long quizId, LocalDateTime purgedAt, String triggerSource) {
        jdbc.update("""
                INSERT INTO quiz_purge_receipt (quiz_id, purged_at, trigger_source)
                VALUES (?, ?, ?)
                """, quizId, purgedAt, triggerSource);
    }
}
