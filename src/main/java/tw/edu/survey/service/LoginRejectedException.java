package tw.edu.survey.service;

public final class LoginRejectedException extends RuntimeException {
    public enum Reason {
        INVALID_CREDENTIALS,
        EMAIL_NOT_VERIFIED,
        ACCOUNT_SUSPENDED
    }

    private final Reason reason;

    LoginRejectedException(Reason reason) {
        super("Login rejected");
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
