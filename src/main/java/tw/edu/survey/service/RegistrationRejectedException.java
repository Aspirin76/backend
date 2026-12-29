package tw.edu.survey.service;

public final class RegistrationRejectedException extends RuntimeException {
    public enum Reason {
        INVALID_ACCOUNT,
        INVALID_PASSWORD_FORMAT,
        INVALID_BIRTH_DATE,
        DUPLICATE_ACCOUNT_OR_EMAIL
    }

    private final Reason reason;

    RegistrationRejectedException(Reason reason) {
        super("Registration rejected");
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
