package tw.edu.survey.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "quiz")
public class Quiz {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "description", nullable = false, columnDefinition = "text")
    private String description;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(name = "is_published", nullable = false, columnDefinition = "tinyint(1)")
    private Boolean isPublished;

    @Column(name = "created_by", nullable = false, length = 50)
    private String createdBy;

    @Column(name = "owner_account", nullable = false, length = 50)
    private String ownerAccount;

    @Column(name = "return_to_account", length = 50)
    private String returnToAccount;

    @Column(name = "share_code", nullable = false, length = 36, columnDefinition = "char(36)")
    private String shareCode;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "deleted_at", columnDefinition = "datetime(3)")
    private LocalDateTime deletedAt;

    @Column(name = "deleted_by", length = 50)
    private String deletedBy;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "created_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime createdAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime updatedAt;

    public static Quiz newDraft(String title, String description, LocalDate startDate, LocalDate endDate,
            String account, LocalDateTime createdAt) {
        var quiz = new Quiz();
        quiz.title = title;
        quiz.description = description;
        quiz.startDate = startDate;
        quiz.endDate = endDate;
        quiz.isPublished = false;
        quiz.createdBy = account;
        quiz.ownerAccount = account;
        quiz.shareCode = UUID.randomUUID().toString();
        quiz.createdAt = createdAt;
        quiz.updatedAt = createdAt;
        return quiz;
    }

    public long id() {
        return id;
    }

    public Long version() {
        return version;
    }

    public String ownerAccount() {
        return ownerAccount;
    }

    public boolean isDraft() {
        return !isPublished && !isTrashed();
    }

    public boolean published() {
        return isPublished;
    }

    public boolean isTrashed() {
        return deletedAt != null;
    }

    public LocalDateTime deletedAt() {
        return deletedAt;
    }

    public boolean isOpenOn(LocalDate date) {
        return isPublished && deletedAt == null && !date.isBefore(startDate) && !date.isAfter(endDate);
    }

    public boolean allowsAnswerFrom(String account) {
        return !account.equals(createdBy) && !account.equals(ownerAccount);
    }

    public String shareCode() {
        return shareCode;
    }

    public String title() {
        return title;
    }

    public String description() {
        return description;
    }

    public LocalDate startDate() {
        return startDate;
    }

    public LocalDate endDate() {
        return endDate;
    }

    public String createdBy() {
        return createdBy;
    }

    public LocalDateTime createdAt() {
        return createdAt;
    }

    public LocalDateTime updatedAt() {
        return updatedAt;
    }
}
