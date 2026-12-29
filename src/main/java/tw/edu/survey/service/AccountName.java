package tw.edu.survey.service;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

final class AccountName {
    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_]{4,50}");

    private AccountName() {
    }

    static Optional<String> normalize(String input) {
        String account = input == null ? "" : input.strip();
        if (!FORMAT.matcher(account).matches()) {
            return Optional.empty();
        }
        return Optional.of(account.toLowerCase(Locale.ROOT));
    }
}
