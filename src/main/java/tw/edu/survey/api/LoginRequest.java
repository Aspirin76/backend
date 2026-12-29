package tw.edu.survey.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank @Size(max = 100) String account,
        @NotEmpty @Size(max = 1024) String password) {
    @Override
    public String toString() {
        return "LoginRequest[redacted]";
    }
}
