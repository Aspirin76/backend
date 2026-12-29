package tw.edu.survey.dao;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Consumer;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class QuizSubmissionDirectoryDao {
    private final NamedParameterJdbcTemplate jdbc;

    QuizSubmissionDirectoryDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<SubmissionSummary> findPage(long quizId, int limit, long offset) {
        var parameters = new MapSqlParameterSource().addValue("quizId", quizId)
                .addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("""
                SELECT id, user_account, name_snapshot, submit_time, updated_at, version
                FROM quiz_submission
                WHERE quiz_id = :quizId
                ORDER BY submit_time DESC, id DESC
                LIMIT :limit OFFSET :offset
                """, parameters, (row, index) -> new SubmissionSummary(row.getLong("id"),
                row.getString("user_account"), row.getString("name_snapshot"),
                row.getObject("submit_time", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getLong("version")));
    }

    public List<OwnSubmissionSummary> findOwnPage(String account, int limit, long offset) {
        var parameters = new MapSqlParameterSource("account", account)
                .addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("""
                SELECT s.id, s.quiz_id, q.title AS quiz_title, q.share_code,
                       s.submit_time, s.updated_at, s.version
                FROM quiz_submission s
                JOIN quiz q ON q.id = s.quiz_id
                WHERE s.user_account = :account
                ORDER BY s.submit_time DESC, s.id DESC
                LIMIT :limit OFFSET :offset
                """, parameters, (row, index) -> new OwnSubmissionSummary(row.getLong("id"), row.getLong("quiz_id"),
                row.getString("quiz_title"), row.getString("share_code"),
                row.getObject("submit_time", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC), row.getLong("version")));
    }

    public List<AnswerSummary> findAnswers(long quizId, long submissionId) {
        var parameters = new MapSqlParameterSource().addValue("quizId", quizId)
                .addValue("submissionId", submissionId);
        return jdbc.query("""
                SELECT q.id AS question_id, q.question_no, q.title AS question_title, q.type AS question_type,
                       o.id AS selected_option_id, o.option_text AS selected_option_text, d.answer_text
                FROM quiz_answer_detail d
                JOIN question q ON q.id = d.question_id AND q.quiz_id = :quizId
                LEFT JOIN question_option o ON o.question_id = q.id AND o.id = d.selected_option_id
                WHERE d.submission_id = :submissionId
                ORDER BY q.question_no, q.id, o.option_no, d.id
                """, parameters, (row, index) -> new AnswerSummary(row.getLong("question_id"),
                row.getInt("question_no"), row.getString("question_title"), row.getString("question_type"),
                row.getObject("selected_option_id", Long.class), row.getString("selected_option_text"),
                row.getString("answer_text")));
    }

    public void readExportRows(long quizId, Consumer<ExportRow> consumer) {
        jdbc.query("""
                SELECT s.id, s.user_account, s.name_snapshot, s.age_snapshot, s.submit_time, s.updated_at, s.version,
                       q.id AS question_id, COALESCE(o.option_text, d.answer_text) AS answer_value
                FROM quiz_submission s
                LEFT JOIN quiz_answer_detail d ON d.submission_id = s.id
                    AND EXISTS (SELECT 1 FROM question target WHERE target.id = d.question_id AND target.quiz_id = s.quiz_id)
                LEFT JOIN question q ON q.id = d.question_id
                LEFT JOIN question_option o ON o.id = d.selected_option_id AND o.question_id = q.id
                WHERE s.quiz_id = :quizId
                ORDER BY s.submit_time DESC, s.id DESC, q.question_no, q.id, o.option_no, d.id
                """, new MapSqlParameterSource("quizId", quizId), row -> {
                    consumer.accept(new ExportRow(row.getLong("id"), row.getString("user_account"),
                            row.getString("name_snapshot"), row.getShort("age_snapshot"),
                            row.getObject("submit_time", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            row.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            row.getLong("version"), row.getObject("question_id", Long.class),
                            row.getString("answer_value")));
                });
    }

    public record ExportRow(long submissionId, String account, String name, short age, Instant submittedAt,
            Instant updatedAt, long submissionVersion, Long questionId, String answer) {
    }

    public record AnswerSummary(long questionId, int questionNo, String questionTitle, String questionType,
            Long selectedOptionId, String selectedOptionText, String answerText) {
    }

    public record OwnSubmissionSummary(long submissionId, long quizId, String quizTitle, String shareCode,
            Instant submittedAt, Instant updatedAt, long submissionVersion) {
    }

    public record SubmissionSummary(long submissionId, String account, String name, Instant submittedAt,
            Instant updatedAt, long submissionVersion) {
    }
}
