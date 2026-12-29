package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;

import javax.sql.DataSource;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.service.QuizUserService;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class QuizUserServiceMysqlTest {
    @Autowired
    private QuizUserService service;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private DataSource dataSource;

    private String fixtureAccount;

    @Test
    void authenticatesUsingTheStoredArgon2HashAndReturnsAccountVersion() {
        fixtureAccount = "svc_" + UUID.randomUUID().toString().replace("-", "");
        String rawPassword = "service-fixture-password";
        entityManager.createNativeQuery("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date, role,
                     is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES
                    (:account, :password, 'Service test', '0900000000', :email, '2000-01-01',
                     'ADMIN', 1, 0, 7, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """)
                .setParameter("account", fixtureAccount)
                .setParameter("password", passwordEncoder.encode(rawPassword))
                .setParameter("email", fixtureAccount + "@example.invalid")
                .executeUpdate();

        var identity = service.authenticate(fixtureAccount.toUpperCase(Locale.ROOT), rawPassword);
        assertThat(identity).isEqualTo(new QuizUserService.AuthenticatedUser(fixtureAccount, "ADMIN", 7));
    }

    @AfterTransaction
    void verifiesThatTheFixtureWasRolledBack() throws SQLException {
        if (fixtureAccount == null) {
            return;
        }
        try (var connection = dataSource.getConnection();
                var query = connection.prepareStatement("SELECT COUNT(*) FROM quiz_user WHERE account = ?")) {
            query.setString(1, fixtureAccount);
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isZero();
            }
        }
    }
}
