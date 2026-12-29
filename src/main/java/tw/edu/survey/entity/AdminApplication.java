package tw.edu.survey.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

@Entity
@Table(name = "admin_application")
public class AdminApplication {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "applicant_account", nullable = false, length = 50)
    private String applicantAccount;

    @Column(name = "reason", nullable = false, length = 500)
    private String reason;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Generated(event = {EventType.INSERT, EventType.UPDATE})
    @Column(name = "pending_flag", columnDefinition = "tinyint", insertable = false, updatable = false)
    private Byte pendingFlag;

    @Column(name = "applied_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime appliedAt;

    @Column(name = "reviewed_by", length = 50)
    private String reviewedBy;

    @Column(name = "reviewed_at", columnDefinition = "datetime(3)")
    private LocalDateTime reviewedAt;

    @Column(name = "review_note", length = 500)
    private String reviewNote;
}
