package tw.edu.survey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import tw.edu.survey.dao.QuizUserDao;
import tw.edu.survey.entity.QuizUser;
import tw.edu.survey.service.LoginRejectedException.Reason;

class QuizUserServiceTest {
    private static final String ACCOUNT = "member_21";
    private static final String PASSWORD = "  fixture-password  ";
    private static final PasswordEncoder ENCODER = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private static final String HASH = ENCODER.encode(PASSWORD);

    private QuizUserDao dao;
    private QuizUserService service;

    @BeforeEach
    void setUp() {
        dao = mock(QuizUserDao.class);
        service = new QuizUserService(dao, ENCODER);
    }

    @Test
    void normalizesAccountAndReturnsOnlyAuthenticatedIdentity() {
        var user = member(true, false);
        when(user.account()).thenReturn(ACCOUNT);
        when(user.role()).thenReturn("MEMBER");
        when(user.authVersion()).thenReturn(4);
        assertThat(service.authenticate("  MEMBER_21  ", PASSWORD))
                .isEqualTo(new QuizUserService.AuthenticatedUser(ACCOUNT, "MEMBER", 4));
    }

    @Test
    void rejectsWrongPasswordWithoutTrimmingIt() {
        member(true, false);
        assertRejected(ACCOUNT, PASSWORD.strip(), Reason.INVALID_CREDENTIALS);
    }

    @Test
    void rejectsUnknownAccountAsInvalidCredentials() {
        when(dao.findById(ACCOUNT)).thenReturn(Optional.empty());
        assertRejected(ACCOUNT, PASSWORD, Reason.INVALID_CREDENTIALS);
    }

    @Test
    void rejectsUnverifiedEmailAfterMatchingPassword() {
        member(false, false);
        assertRejected(ACCOUNT, PASSWORD, Reason.EMAIL_NOT_VERIFIED);
    }

    @Test
    void rejectsSuspendedAccountAfterMatchingPassword() {
        member(true, true);
        assertRejected(ACCOUNT, PASSWORD, Reason.ACCOUNT_SUSPENDED);
    }

    @Test
    void doesNotRevealAccountStatusWhenPasswordIsWrong() {
        var user = member(false, true);
        assertRejected(ACCOUNT, "wrong fixture password", Reason.INVALID_CREDENTIALS);
        verify(user, never()).isSuspended();
        verify(user, never()).isVerified();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"abc", "member@example.invalid", "ｍember"})
    void rejectsInvalidAccountWithoutLookingItUp(String input) {
        assertRejected(input, PASSWORD, Reason.INVALID_CREDENTIALS);
        verifyNoInteractions(dao);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void rejectsMissingPasswordWithoutLookingUpAccount(String input) {
        assertRejected(ACCOUNT, input, Reason.INVALID_CREDENTIALS);
        verifyNoInteractions(dao);
    }

    private QuizUser member(boolean verified, boolean suspended) {
        var user = mock(QuizUser.class);
        when(user.passwordHash()).thenReturn(HASH);
        when(user.isVerified()).thenReturn(verified);
        when(user.isSuspended()).thenReturn(suspended);
        when(dao.findById(ACCOUNT)).thenReturn(Optional.of(user));
        return user;
    }

    private void assertRejected(String account, String password, Reason reason) {
        var error = assertThrows(LoginRejectedException.class, () -> service.authenticate(account, password));
        assertThat(error.reason()).isEqualTo(reason);
    }
}
