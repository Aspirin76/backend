package tw.edu.survey.dao;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.edu.survey.entity.QuestionOption;

public interface QuestionOptionDao extends JpaRepository<QuestionOption, Long> {
    List<QuestionOption> findByQuestionIdInOrderByQuestionIdAscOptionNoAscIdAsc(List<Long> questionIds);
}
