package tw.edu.survey.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

final class QuizUserBirthDate {
    private static final ZoneId SURVEY_ZONE = ZoneId.of("Asia/Taipei");
    private static final LocalDate MYSQL_DATE_START = LocalDate.of(1000, 1, 1);

    private QuizUserBirthDate() {
    }

    static boolean isValid(LocalDate birthDate, Instant now) {
        return birthDate != null && !birthDate.isBefore(MYSQL_DATE_START)
                && !birthDate.isAfter(now.atZone(SURVEY_ZONE).toLocalDate());
    }
}
