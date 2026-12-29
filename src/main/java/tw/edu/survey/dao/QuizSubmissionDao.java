package tw.edu.survey.dao;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import tw.edu.survey.entity.QuizSubmission;

public interface QuizSubmissionDao extends JpaRepository<QuizSubmission, Long> {
    @Modifying
    @Query("DELETE FROM QuizSubmission s WHERE s.quizId = :quizId")
    void deleteForQuizPurge(@Param("quizId") long quizId);

    long countByQuizId(long quizId);

    long countByUserAccount(String userAccount);

    boolean existsByQuizId(long quizId);

    boolean existsByQuizIdAndUserAccount(long quizId, String userAccount);

    Optional<QuizSubmission> findByQuizIdAndUserAccount(long quizId, String userAccount);

    Optional<QuizSubmission> findByIdAndQuizId(long id, long quizId);

    @Modifying
    @Query("""
            UPDATE QuizSubmission s SET s.version = s.version + 1, s.updatedAt = :updatedAt
            WHERE s.id = :id AND s.userAccount = :account AND s.version = :version
            """)
    int advanceVersion(@Param("id") long id, @Param("account") String account,
            @Param("version") long version, @Param("updatedAt") LocalDateTime updatedAt);

    @Query("""
            SELECT s FROM QuizSubmission s
            WHERE s.userAccount = :account
              AND s.quizId = (SELECT q.id FROM Quiz q WHERE q.shareCode = :shareCode)
            """)
    Optional<QuizSubmission> findOwnByShareCode(@Param("account") String account, @Param("shareCode") String shareCode);
}
