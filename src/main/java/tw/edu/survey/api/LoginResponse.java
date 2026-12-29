package tw.edu.survey.api;

public record LoginResponse(String token, String tokenType, long expiresIn, String account, String role) {
    @Override
    public String toString() {
        return "LoginResponse[redacted]";
    }
}
