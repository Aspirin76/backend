package tw.edu.survey.dao;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import tw.edu.survey.entity.Quiz;

public interface QuizDao extends JpaRepository<Quiz, Long> {
    @Query("""
            SELECT q FROM Quiz q WHERE q.shareCode = :shareCode AND q.isPublished = true
                AND q.deletedAt IS NULL AND q.startDate <= :today AND q.endDate >= :today
            """)
    Optional<Quiz> findOpenByShareCode(@Param("shareCode") String shareCode, @Param("today") LocalDate today);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT q FROM Quiz q WHERE q.shareCode = :shareCode")
    Optional<Quiz> lockByShareCode(@Param("shareCode") String shareCode);

    @Query("""
            SELECT q.id FROM Quiz q WHERE q.deletedAt <= :cutoff AND q.id > :afterId
            ORDER BY q.id
            """)
    List<Long> findExpiredTrashIds(@Param("cutoff") LocalDateTime cutoff, @Param("afterId") long afterId,
            Pageable pageable);

    boolean existsByIdAndDeletedAtIsNull(long id);

    @Query("SELECT q.ownerAccount FROM Quiz q WHERE q.id = :id")
    Optional<String> findOwnerAccount(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT q FROM Quiz q WHERE q.id = :id")
    Optional<Quiz> lockQuiz(@Param("id") long id);

    @Modifying
    @Query("""
            UPDATE Quiz q SET q.version = q.version + 1, q.updatedAt = :updatedAt
            WHERE q.id = :id AND q.version = :version
            """)
    int advanceVersion(@Param("id") long id, @Param("version") long version,
            @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying
    @Query("""
            UPDATE Quiz q SET q.isPublished = true, q.version = q.version + 1, q.updatedAt = :updatedAt
            WHERE q.id = :id AND q.version = :version AND q.isPublished = false AND q.deletedAt IS NULL
            """)
    int publish(@Param("id") long id, @Param("version") long version,
            @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying
    @Query("""
            UPDATE Quiz q SET q.isPublished = false, q.version = q.version + 1, q.updatedAt = :updatedAt
            WHERE q.id = :id AND q.version = :version AND q.isPublished = true AND q.deletedAt IS NULL
            """)
    int unpublish(@Param("id") long id, @Param("version") long version,
            @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying
    @Query("""
            UPDATE Quiz q
            SET q.isPublished = false, q.deletedAt = :movedAt, q.deletedBy = :account,
                q.version = q.version + 1, q.updatedAt = :movedAt
            WHERE q.id = :id AND q.version = :version AND q.deletedAt IS NULL
            """)
    int moveToTrash(@Param("id") long id, @Param("account") String account,
            @Param("version") long version, @Param("movedAt") LocalDateTime movedAt);

    @Modifying
    @Query("""
            UPDATE Quiz q
            SET q.isPublished = false, q.deletedAt = null, q.deletedBy = null,
                q.version = q.version + 1, q.updatedAt = :restoredAt
            WHERE q.id = :id AND q.version = :version AND q.deletedAt > :restoreCutoff
            """)
    int restoreFromTrash(@Param("id") long id, @Param("version") long version,
            @Param("restoredAt") LocalDateTime restoredAt, @Param("restoreCutoff") LocalDateTime restoreCutoff);

    @Modifying
    @Query("DELETE FROM Quiz q WHERE q.id = :id AND q.version = :version AND q.deletedAt IS NOT NULL")
    int purgeTrashed(@Param("id") long id, @Param("version") long version);

    @Modifying
    @Query("""
            UPDATE Quiz q
            SET q.title = :title, q.description = :description, q.startDate = :startDate,
                q.endDate = :endDate, q.version = q.version + 1, q.updatedAt = :updatedAt
            WHERE q.id = :id AND q.version = :version AND q.deletedAt IS NULL
            """)
    int updateBasics(@Param("id") long id, @Param("version") long version, @Param("title") String title,
            @Param("description") String description, @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate, @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE Quiz q
            SET q.returnToAccount = CASE
                    WHEN :rememberOwner = true AND q.returnToAccount IS NULL THEN :currentOwner
                    ELSE q.returnToAccount END,
                q.ownerAccount = :newOwner, q.isPublished = false,
                q.version = q.version + 1, q.updatedAt = :modifiedAt
            WHERE q.ownerAccount = :currentOwner
            """)
    int takeOverOwnedQuizzes(@Param("currentOwner") String currentOwner, @Param("newOwner") String newOwner,
            @Param("modifiedAt") LocalDateTime modifiedAt, @Param("rememberOwner") boolean rememberOwner);

    @Query("SELECT q.returnToAccount AS recipient, q.version AS version FROM Quiz q WHERE q.id = :id")
    Optional<ReturnState> findReturnState(@Param("id") long id);

    @Modifying
    @Query("""
            UPDATE Quiz q
            SET q.ownerAccount = :recipient, q.returnToAccount = null, q.isPublished = false,
                q.version = q.version + 1, q.updatedAt = :modifiedAt
            WHERE q.id = :id AND q.returnToAccount = :recipient AND q.version = :version
              AND q.ownerAccount <> :recipient
            """)
    int returnManagement(@Param("id") long id, @Param("recipient") String recipient, @Param("version") long version,
            @Param("modifiedAt") LocalDateTime modifiedAt);

    interface ReturnState {
        String getRecipient();

        long getVersion();
    }
}
