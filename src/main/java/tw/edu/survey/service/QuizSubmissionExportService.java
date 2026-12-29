package tw.edu.survey.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizDao;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao;
import tw.edu.survey.dao.QuizSubmissionDirectoryDao.ExportRow;
import tw.edu.survey.service.QuizQuestionReader.Item;

@Service
public class QuizSubmissionExportService {
    private final QuizManagementAccess access;
    private final QuizDao quizzes;
    private final QuizQuestionReader questions;
    private final QuizSubmissionDirectoryDao directory;

    QuizSubmissionExportService(QuizManagementAccess access, QuizDao quizzes,
            QuizQuestionReader questions, QuizSubmissionDirectoryDao directory) {
        this.access = access;
        this.quizzes = quizzes;
        this.questions = questions;
        this.directory = directory;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public byte[] export(String account, long quizId) {
        access.requireManager(account, quizId);
        if (!quizzes.existsByIdAndDeletedAtIsNull(quizId)) {
            throw new InTrash();
        }
        var csv = new CsvRows(questions.findByQuizId(quizId));
        directory.readExportRows(quizId, csv::add);
        return csv.finish();
    }

    private static final class CsvRows {
        private final StringBuilder out = new StringBuilder("\uFEFF");
        private final List<Item> questions;
        private final Map<Long, StringJoiner> answers = new HashMap<>();
        private ExportRow current;

        CsvRows(List<Item> questions) {
            this.questions = questions;
            var header = new ArrayList<>(List.of("submissionId", "account", "name", "age", "submittedAt", "updatedAt",
                    "submissionVersion"));
            for (var question : questions) {
                header.add("Q" + question.questionNo() + " " + question.title());
            }
            appendRow(header);
        }

        void add(ExportRow row) {
            if (current == null || current.submissionId() != row.submissionId()) {
                appendCurrent();
                current = row;
                answers.clear();
            }
            if (row.questionId() != null && row.answer() != null) {
                answers.computeIfAbsent(row.questionId(), id -> new StringJoiner("\n")).add(row.answer());
            }
        }

        byte[] finish() {
            appendCurrent();
            return out.toString().getBytes(StandardCharsets.UTF_8);
        }

        private void appendCurrent() {
            if (current == null) {
                return;
            }
            var cells = new ArrayList<>(List.of(Long.toString(current.submissionId()), current.account(), current.name(),
                    Short.toString(current.age()), current.submittedAt().toString(), current.updatedAt().toString(),
                    Long.toString(current.submissionVersion())));
            for (var question : questions) {
                var answer = answers.get(question.id());
                cells.add(answer == null ? "" : answer.toString());
            }
            appendRow(cells);
        }

        private void appendRow(List<String> cells) {
            var row = new StringJoiner(",");
            for (String cell : cells) {
                row.add("\"" + spreadsheetText(cell).replace("\"", "\"\"") + "\"");
            }
            out.append(row).append("\r\n");
        }

        private static String spreadsheetText(String value) {
            // Spreadsheet apps can evaluate user-provided cells as formulas even inside CSV quotes.
            String leading = value.stripLeading();
            if (value.startsWith("\t") || value.startsWith("\r") || value.startsWith("\n")
                    || (!leading.isEmpty() && "=+-@＝＋－＠".indexOf(leading.charAt(0)) >= 0)) {
                return "'" + value;
            }
            return value;
        }
    }

    public static final class InTrash extends RuntimeException {
        private InTrash() {
            super("問卷在垃圾桶中，無法匯出填答紀錄");
        }
    }
}
