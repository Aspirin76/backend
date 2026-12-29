package tw.edu.survey.service;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import tw.edu.survey.dao.QuestionDao;
import tw.edu.survey.dao.QuestionOptionDao;
import tw.edu.survey.entity.Question;
import tw.edu.survey.entity.QuestionOption;

@Component
public class QuizQuestionReader {
    private final QuestionDao questions;
    private final QuestionOptionDao options;

    QuizQuestionReader(QuestionDao questions, QuestionOptionDao options) {
        this.questions = questions;
        this.options = options;
    }

    List<Item> findByQuizId(long quizId) {
        var storedQuestions = questions.findByQuizIdOrderByQuestionNoAscIdAsc(quizId);
        var questionIds = storedQuestions.stream().map(Question::id).toList();
        Map<Long, List<Option>> byQuestion = questionIds.isEmpty() ? Map.of()
                : options.findByQuestionIdInOrderByQuestionIdAscOptionNoAscIdAsc(questionIds).stream()
                        .collect(groupingBy(QuestionOption::questionId,
                                mapping(option -> new Option(option.id(), option.number(), option.text()), toList())));
        return storedQuestions.stream()
                .map(question -> new Item(question.id(), question.number(), question.title(), question.type(),
                        question.required(), byQuestion.getOrDefault(question.id(), List.of())))
                .toList();
    }

    public record Item(long id, int questionNo, String title, String type, boolean required, List<Option> options) {
    }

    public record Option(long id, int optionNo, String text) {
    }
}
