package tw.edu.survey.dao;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import tw.edu.survey.entity.QuizOperation;
import tw.edu.survey.entity.QuizOperationId;

public interface QuizOperationDao extends JpaRepository<QuizOperation, QuizOperationId> {
    @Modifying
    @Query("DELETE FROM QuizOperation o WHERE o.quizId = :quizId")
    void deleteForQuizPurge(@Param("quizId") long quizId);
}
