package tw.edu.survey.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizAnswerDetailDao;
import tw.edu.survey.dao.QuizSubmissionDao;
import tw.edu.survey.service.QuizQuestionReader.Item;

@Service
public class QuizStatisticsService {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final QuizManagementAccess access;
    private final QuizQuestionReader questions;
    private final QuizSubmissionDao submissions;
    private final QuizAnswerDetailDao details;

    QuizStatisticsService(QuizManagementAccess access, QuizQuestionReader questions,
            QuizSubmissionDao submissions, QuizAnswerDetailDao details) {
        this.access = access;
        this.questions = questions;
        this.submissions = submissions;
        this.details = details;
    }

    // A concurrent response edit must not change the counts between queries.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Statistics find(String account, long quizId) {
        access.requireManager(account, quizId);

        long totalRespondents = submissions.countByQuizId(quizId);
        var respondents = new HashMap<Long, Long>();
        for (var count : details.countRespondentsByQuestion(quizId)) {
            respondents.put(count.getQuestionId(), count.getAnswerCount());
        }
        var votes = new HashMap<Long, Long>();
        for (var count : details.countVotesByOption(quizId)) {
            votes.put(count.getOptionId(), count.getVoteCount());
        }
        var items = questions.findByQuizId(quizId).stream()
                .map(question -> summarize(question, respondents.getOrDefault(question.id(), 0L), votes))
                .toList();
        return new Statistics(quizId, totalRespondents, items);
    }

    private static QuestionStatistics summarize(Item question, long answerCount, Map<Long, Long> votes) {
        long totalSelections = question.options().stream()
                .mapToLong(option -> votes.getOrDefault(option.id(), 0L))
                .sum();
        long denominator = switch (question.type()) {
            case "MULTIPLE" -> totalSelections;
            case "SINGLE" -> answerCount;
            default -> 0L;
        };
        var options = question.options().stream().map(option -> {
            long voteCount = votes.getOrDefault(option.id(), 0L);
            return new OptionStatistics(option.id(), option.optionNo(), option.text(), voteCount,
                    percentage(voteCount, denominator));
        }).toList();
        return new QuestionStatistics(question.id(), question.questionNo(), question.title(), question.type(),
                answerCount, totalSelections, denominator, options);
    }

    private static BigDecimal percentage(long votes, long denominator) {
        if (denominator == 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return BigDecimal.valueOf(votes).multiply(HUNDRED)
                .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
    }

    public record Statistics(long quizId, long totalRespondents, List<QuestionStatistics> questions) {
    }

    public record QuestionStatistics(long id, int questionNo, String title, String type, long answerCount,
            long totalSelections, long denominator, List<OptionStatistics> options) {
    }

    public record OptionStatistics(long id, int optionNo, String text, long voteCount, BigDecimal percentage) {
    }
}
