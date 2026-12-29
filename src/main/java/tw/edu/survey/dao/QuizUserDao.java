package tw.edu.survey.dao;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import tw.edu.survey.entity.QuizUser;

public interface QuizUserDao extends JpaRepository<QuizUser, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM QuizUser u WHERE u.account = :account")
    Optional<QuizUser> lockAccount(@Param("account") String account);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM QuizUser u WHERE u.account IN :accounts ORDER BY u.account")
    List<QuizUser> lockAccounts(@Param("accounts") List<String> accounts);

    @Query("""
            SELECT u FROM QuizUser u
            WHERE u.account = :account AND u.authVersion = :version
              AND u.isVerified = true AND u.isSuspended = false
              AND NOT EXISTS (SELECT r.jti FROM JwtRevocation r WHERE r.jti = :tokenId)
            """)
    Optional<QuizUser> findAuthenticatedAccount(@Param("account") String account, @Param("version") int version,
            @Param("tokenId") String tokenId);
}
