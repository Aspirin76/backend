package tw.edu.survey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

import tw.edu.survey.dao.QuizUserRegistrationDao;
import tw.edu.survey.service.RegistrationRejectedException.Reason;

class QuizUserRegistrationServiceTest {
    private static final String PASSWORD = "FixtureP1234";
    private static final LocalDate BIRTH_DATE = LocalDate.of(2000, 1, 1);

    private QuizUserRegistrationDao dao;
    private PasswordEncoder encoder;
    private QuizUserRegistrationService service;

    @BeforeEach
    void setUp() {
        dao = mock(QuizUserRegistrationDao.class);
        encoder = mock(PasswordEncoder.class);
        service = new QuizUserRegistrationService(dao, encoder);
    }

    @Test
    void rejectsFutureBirthDatesBeforePasswordEncodingOrInsertion() {
        var tomorrow = LocalDate.now(ZoneId.of("Asia/Taipei")).plusDays(1);
        var failure = assertThrows(RegistrationRejectedException.class,
                () -> register("member_a", PASSWORD, tomorrow));
        assertThat(failure.reason()).isEqualTo(Reason.INVALID_BIRTH_DATE);
        verifyNoInteractions(encoder, dao);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Aa12345", "Aa123456789012345", "ABCDEFGH", "12345678", "Abc1234!", "Ab1234貓狗"})
    void rejectsPasswordsOutsideTheAsciiAlphanumericPolicy(String password) {
        var failure = assertThrows(RegistrationRejectedException.class,
                () -> register("member_a", password, BIRTH_DATE));
        assertThat(failure.reason()).isEqualTo(Reason.INVALID_PASSWORD_FORMAT);
        verifyNoInteractions(encoder, dao);
    }

    @Test
    void classifiesMysqlDuplicateEntriesAsRegistrationConflicts() {
        when(encoder.encode(PASSWORD)).thenReturn("test-hash");
        doThrow(mysqlError(1062)).when(dao).insert(any());
        var failure = assertThrows(RegistrationRejectedException.class,
                () -> register("member_a", PASSWORD, BIRTH_DATE));
        assertThat(failure.reason()).isEqualTo(Reason.DUPLICATE_ACCOUNT_OR_EMAIL);
    }

    @Test
    void doesNotClassifyOtherIntegrityViolationsAsDuplicateEntries() {
        when(encoder.encode(PASSWORD)).thenReturn("test-hash");
        var originalFailure = mysqlError(3819);
        doThrow(originalFailure).when(dao).insert(any());
        var failure = assertThrows(DataIntegrityViolationException.class,
                () -> register("member_a", PASSWORD, BIRTH_DATE));
        assertThat(failure).isSameAs(originalFailure);
    }

    private void register(String account, String password, LocalDate birthDate) {
        service.register(account, password, "Member", "0912345678", "member@example.invalid", birthDate);
    }

    private static DataIntegrityViolationException mysqlError(int errorCode) {
        return new DataIntegrityViolationException("fixture", new SQLException("fixture", "23000", errorCode));
    }
}
