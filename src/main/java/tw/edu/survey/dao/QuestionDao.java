package tw.edu.survey.dao;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import tw.edu.survey.entity.Question;

public interface QuestionDao extends JpaRepository<Question, Long> {
    List<Question> findByQuizIdOrderByQuestionNoAscIdAsc(long quizId);

    Optional<Question> findByIdAndQuizId(long id, long quizId);

    long countByQuizId(long quizId);

    @Query("SELECT COALESCE(MAX(q.questionNo), 0) FROM Question q WHERE q.quizId = :quizId")
    int lastNumber(@Param("quizId") long quizId);
}
