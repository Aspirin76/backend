package tw.edu.survey.service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

final class QuizBasicFields {
    private static final LocalDate MYSQL_MIN_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MYSQL_MAX_DATE = LocalDate.of(9999, 12, 31);
    private static final int MAX_DESCRIPTION_BYTES = 65_535;

    private QuizBasicFields() {
    }

    static boolean validDates(LocalDate startDate, LocalDate endDate) {
        return !startDate.isBefore(MYSQL_MIN_DATE) && !endDate.isAfter(MYSQL_MAX_DATE) && !endDate.isBefore(startDate);
    }

    static boolean fitsDescription(String description) {
        return description.getBytes(StandardCharsets.UTF_8).length <= MAX_DESCRIPTION_BYTES;
    }
}
