package tw.edu.survey.service;

import java.util.regex.Pattern;

public final class PasswordPolicy {
    public static final String FORMAT = "(?=.*[A-Za-z])(?=.*[0-9])[A-Za-z0-9]{8,16}";
    private static final Pattern PATTERN = Pattern.compile(FORMAT);

    private PasswordPolicy() {
    }

    public static boolean isValid(String password) {
        return password != null && PATTERN.matcher(password).matches();
    }
}
