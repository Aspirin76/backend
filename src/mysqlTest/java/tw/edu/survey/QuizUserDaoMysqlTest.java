package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.UUID;

import javax.sql.DataSource;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import tw.edu.survey.dao.QuizUserDao;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class QuizUserDaoMysqlTest {
    @Autowired
    private QuizUserDao quizUserDao;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private DataSource dataSource;

    private String fixtureAccount;

    @Test
    void findsByAccountButNotByEmail() {
        fixtureAccount = newAccount();
        String email = fixtureAccount + "@example.invalid";
        entityManager.createNativeQuery("""
                INSERT INTO quiz_user
                    (account, password, name, phone, email, birth_date, created_at, updated_at)
                VALUES
                    (:account, :password, 'DAO test', '0900000000', :email, '2000-01-01',
                     UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """)
                .setParameter("account", fixtureAccount)
                .setParameter("password", "test-fixture")
                .setParameter("email", email)
                .executeUpdate();

        var user = quizUserDao.findById(fixtureAccount).orElseThrow();
        var identifier = entityManager.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(user);
        assertThat(identifier).isEqualTo(fixtureAccount);
        assertThat(quizUserDao.findById(email)).isEmpty();
    }

    @Test
    void returnsEmptyForUnknownAccount() {
        assertThat(quizUserDao.findById(newAccount())).isEmpty();
    }

    @AfterTransaction
    void verifiesThatTheFixtureWasRolledBack() throws SQLException {
        if (fixtureAccount == null) {
            return;
        }
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement("SELECT COUNT(*) FROM quiz_user WHERE account = ?")) {
            statement.setString(1, fixtureAccount);
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isZero();
            }
        }
    }

    private static String newAccount() {
        return "dao_" + UUID.randomUUID().toString().replace("-", "");
    }
}
