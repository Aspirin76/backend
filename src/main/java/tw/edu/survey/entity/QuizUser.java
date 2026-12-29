package tw.edu.survey.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "quiz_user")
public class QuizUser {
    @Id
    @Column(name = "account", nullable = false, length = 50)
    private String account;

    @Column(name = "password", nullable = false, length = 255)
    private String password;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "phone", nullable = false, length = 50)
    private String phone;

    @Column(name = "email", nullable = false, length = 100)
    private String email;

    @Column(name = "birth_date", nullable = false)
    private LocalDate birthDate;

    @Column(name = "role", nullable = false, length = 20)
    private String role;

    @Column(name = "is_verified", nullable = false, columnDefinition = "tinyint(1)")
    private Boolean isVerified;

    @Column(name = "is_suspended", nullable = false, columnDefinition = "tinyint(1)")
    private Boolean isSuspended;

    @Column(name = "auth_version", nullable = false)
    private Integer authVersion;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "created_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime createdAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at", nullable = false, columnDefinition = "datetime(3)")
    private LocalDateTime updatedAt;

    public static QuizUser newMember(String account, String passwordHash, String name, String phone, String email,
            LocalDate birthDate, LocalDateTime registeredAt) {
        var user = new QuizUser();
        user.account = account;
        user.password = passwordHash;
        user.name = name;
        user.phone = phone;
        user.email = email;
        user.birthDate = birthDate;
        user.role = "MEMBER";
        user.isVerified = false;
        user.isSuspended = false;
        user.authVersion = 0;
        user.createdAt = registeredAt;
        user.updatedAt = registeredAt;
        return user;
    }

    public void updateProfile(String name, String phone, LocalDate birthDate, LocalDateTime modifiedAt) {
        this.name = name;
        this.phone = phone;
        this.birthDate = birthDate;
        this.updatedAt = modifiedAt;
    }

    public void promoteToAdmin(LocalDateTime modifiedAt) {
        this.role = "ADMIN";
        updateAuthenticationVersion(modifiedAt);
    }

    public void demoteToMember(LocalDateTime modifiedAt) {
        this.role = "MEMBER";
        updateAuthenticationVersion(modifiedAt);
    }

    public void suspend(LocalDateTime modifiedAt) {
        this.isSuspended = true;
        updateAuthenticationVersion(modifiedAt);
    }

    public void restoreAccess(LocalDateTime modifiedAt) {
        this.isSuspended = false;
        updateAuthenticationVersion(modifiedAt);
    }

    private void updateAuthenticationVersion(LocalDateTime modifiedAt) {
        this.authVersion = Math.incrementExact(this.authVersion);
        this.updatedAt = modifiedAt;
    }

    public String account() {
        return account;
    }

    public String name() {
        return name;
    }

    public String phone() {
        return phone;
    }

    public String email() {
        return email;
    }

    public LocalDate birthDate() {
        return birthDate;
    }

    public String passwordHash() {
        return password;
    }

    public String role() {
        return role;
    }

    public boolean isVerified() {
        return Boolean.TRUE.equals(isVerified);
    }

    public boolean isSuspended() {
        return Boolean.TRUE.equals(isSuspended);
    }

    public int authVersion() {
        return authVersion;
    }
}
