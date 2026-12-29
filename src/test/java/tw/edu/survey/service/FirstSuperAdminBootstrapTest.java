package tw.edu.survey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tw.edu.survey.service.FirstSuperAdminBootstrap.Result;

class FirstSuperAdminBootstrapTest {
    private final DataSource dataSource = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement lock = mock(PreparedStatement.class);
    private final PreparedStatement release = mock(PreparedStatement.class);
    private final PreparedStatement existing = mock(PreparedStatement.class);
    private final PreparedStatement update = mock(PreparedStatement.class);
    private final ResultSet lockResult = mock(ResultSet.class);
    private final ResultSet adminResult = mock(ResultSet.class);
    private final FirstSuperAdminBootstrap bootstrap = new FirstSuperAdminBootstrap(dataSource);

    @BeforeEach
    void configureDatabase() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT GET_LOCK(?, 10)")).thenReturn(lock);
        when(connection.prepareStatement("DO RELEASE_LOCK(?)")).thenReturn(release);
        when(connection.prepareStatement(startsWith("SELECT EXISTS"))).thenReturn(existing);
        when(connection.prepareStatement(startsWith("UPDATE quiz_user"))).thenReturn(update);
        when(lock.executeQuery()).thenReturn(lockResult);
        when(lockResult.next()).thenReturn(true);
        when(lockResult.getInt(1)).thenReturn(1);
        when(adminResult.next()).thenReturn(true);
        when(existing.executeQuery()).thenReturn(adminResult);
    }

    @Test
    void commitsTheFirstPromotionBeforeReleasingTheLock() throws SQLException {
        when(update.executeUpdate()).thenReturn(1);
        assertThat(bootstrap.promote("SURVEY_OWNER")).isEqualTo(Result.PROMOTED);
        var order = inOrder(lock, existing, update, connection, release);
        order.verify(lock).executeQuery();
        order.verify(connection).setAutoCommit(false);
        order.verify(existing).executeQuery();
        order.verify(update).setString(1, "survey_owner");
        order.verify(update).executeUpdate();
        order.verify(connection).commit();
        order.verify(release).execute();
    }

    @Test
    void refusesToUpdateAnythingWhenASuperAdminAlreadyExists() throws SQLException {
        when(adminResult.getBoolean(1)).thenReturn(true);
        assertThat(bootstrap.promote("survey_owner")).isEqualTo(Result.ALREADY_INITIALIZED);
        verifyNoInteractions(update);
        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(release).execute();
    }

    @Test
    void refusesAnAccountWithoutAQualifyingVerifiedMemberRow() throws SQLException {
        when(update.executeUpdate()).thenReturn(0);
        assertThat(bootstrap.promote("survey_owner")).isEqualTo(Result.INELIGIBLE_ACCOUNT);
        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    @Test
    void doesNotStartATransactionWhenTheLockIsBusy() throws SQLException {
        when(lockResult.getInt(1)).thenReturn(0);
        assertThat(bootstrap.promote("survey_owner")).isEqualTo(Result.LOCK_BUSY);
        verify(connection, never()).setAutoCommit(false);
        verifyNoInteractions(existing, update, release);
    }

    @Test
    void rollsBackAWriteFailureBeforeReleasingTheLock() throws SQLException {
        when(update.executeUpdate()).thenThrow(new SQLException("fixture error"));
        assertThrows(SQLException.class, () -> bootstrap.promote("survey_owner"));
        var order = inOrder(connection, release);
        order.verify(connection).rollback();
        order.verify(release).execute();
        verify(connection, never()).commit();
    }
}
