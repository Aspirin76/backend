package tw.edu.survey.api;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = true)
public record RegisterRequest(
        @NotBlank @Size(max = 100) String account,
        @NotBlank @Size(max = 256) String password,
        @NotBlank @Size(max = RegisterRequest.MAX_NAME_LENGTH) String name,
        @NotBlank @Pattern(regexp = RegisterRequest.PHONE_PATTERN) String phone,
        @NotBlank @Email @Size(max = 100) String email,
        @NotNull LocalDate birthDate) {
    static final int MAX_NAME_LENGTH = 100;
    static final String PHONE_PATTERN = "09[0-9]{8}";

    public RegisterRequest {
        name = name == null ? null : name.strip();
        phone = phone == null ? null : phone.strip();
        email = email == null ? null : email.strip();
    }

    @Override
    public String toString() {
        return "RegisterRequest[redacted]";
    }
}
