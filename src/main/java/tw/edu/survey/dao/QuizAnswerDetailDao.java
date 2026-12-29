package tw.edu.survey.dao;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import tw.edu.survey.entity.QuizAnswerDetail;

public interface QuizAnswerDetailDao extends JpaRepository<QuizAnswerDetail, Long> {
    List<QuizAnswerDetail> findBySubmissionIdOrderByQuestionIdAscIdAsc(long submissionId);

    @Query("""
            SELECT d.questionId AS questionId, COUNT(DISTINCT d.submissionId) AS answerCount
            FROM QuizAnswerDetail d, QuizSubmission s
            WHERE d.submissionId = s.id AND s.quizId = :quizId
            GROUP BY d.questionId
            """)
    List<QuestionAnswerCount> countRespondentsByQuestion(@Param("quizId") long quizId);

    @Query("""
            SELECT d.selectedOptionId AS optionId, COUNT(DISTINCT d.submissionId) AS voteCount
            FROM QuizAnswerDetail d, QuizSubmission s
            WHERE d.submissionId = s.id AND s.quizId = :quizId AND d.selectedOptionId IS NOT NULL
            GROUP BY d.selectedOptionId
            """)
    List<OptionVoteCount> countVotesByOption(@Param("quizId") long quizId);

    interface QuestionAnswerCount {
        long getQuestionId();

        long getAnswerCount();
    }

    interface OptionVoteCount {
        long getOptionId();

        long getVoteCount();
    }
}
