package tw.edu.survey.service;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.stereotype.Component;

@Component
public class FirstSuperAdminBootstrap {
    private static final String LOCK_NAME = "dynamic_survey:first_super_admin";

    private final DataSource dataSource;

    public FirstSuperAdminBootstrap(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public Result promote(String input) throws SQLException {
        var account = AccountName.normalize(input).orElse(null);
        if (account == null) {
            return Result.INELIGIBLE_ACCOUNT;
        }
        try (var connection = dataSource.getConnection()) {
            if (!acquireLock(connection)) {
                return Result.LOCK_BUSY;
            }
            try {
                return promoteUnderLock(connection, account);
            } finally {
                releaseLock(connection);
            }
        }
    }

    private static Result promoteUnderLock(Connection connection, String account) throws SQLException {
        connection.setAutoCommit(false);
        try {
            if (hasSuperAdmin(connection)) {
                connection.rollback();
                return Result.ALREADY_INITIALIZED;
            }
            try (var update = connection.prepareStatement("""
                    UPDATE quiz_user
                    SET role = 'SUPER_ADMIN', auth_version = auth_version + 1, updated_at = UTC_TIMESTAMP(3)
                    WHERE account = ? AND role = 'MEMBER' AND is_verified = 1 AND is_suspended = 0
                    """)) {
                update.setString(1, account);
                if (update.executeUpdate() != 1) {
                    connection.rollback();
                    return Result.INELIGIBLE_ACCOUNT;
                }
            }
            connection.commit();
            return Result.PROMOTED;
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
    }

    private static boolean hasSuperAdmin(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT EXISTS(SELECT 1 FROM quiz_user WHERE role = 'SUPER_ADMIN')
                """); var rows = query.executeQuery()) {
            if (!rows.next()) {
                throw new SQLException("The super admin state query did not return a row.");
            }
            return rows.getBoolean(1);
        }
    }

    private static boolean acquireLock(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("SELECT GET_LOCK(?, 10)")) {
            query.setString(1, LOCK_NAME);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("The bootstrap lock query did not return a row.");
                }
                int result = rows.getInt(1);
                if (rows.wasNull()) {
                    throw new SQLException("MySQL could not acquire the bootstrap lock.");
                }
                return result == 1;
            }
        }
    }

    private static void releaseLock(Connection connection) throws SQLException {
        try (var release = connection.prepareStatement("DO RELEASE_LOCK(?)")) {
            release.setString(1, LOCK_NAME);
            release.execute();
        }
    }

    public enum Result {
        PROMOTED(0), ALREADY_INITIALIZED(3), INELIGIBLE_ACCOUNT(4), LOCK_BUSY(5);

        private final int exitCode;

        Result(int exitCode) {
            this.exitCode = exitCode;
        }

        public int exitCode() {
            return exitCode;
        }
    }
}
