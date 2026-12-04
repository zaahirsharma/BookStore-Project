package bookstore.users;

import java.util.Locale;
import java.util.regex.Pattern;

public final class EmailAddress {
    public static final String INVALID_MESSAGE = "Enter a valid email address.";

    private static final String MIGRATION_DOMAIN = "@bookstore.invalid";
    private static final String ATOM = "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+";
    private static final String LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?";
    private static final Pattern ADDRESS = Pattern.compile(ATOM + "(?:\\." + ATOM + ")*@"
            + LABEL + "(?:\\." + LABEL + ")+");

    private EmailAddress() {}

    /** Return a canonical address suitable for account signup or an email change. */
    public static String normalize(String input) {
        String address = input.strip();
        if (input.indexOf('\r') >= 0 || input.indexOf('\n') >= 0 || address.length() > 254
                || address.indexOf('@') > 64 || !ADDRESS.matcher(address).matches()) {
            throw new IllegalArgumentException(INVALID_MESSAGE);
        }
        String canonical = address.toLowerCase(Locale.ROOT);
        if (isMigrationPlaceholder(canonical)) {
            throw new IllegalArgumentException(INVALID_MESSAGE);
        }
        return canonical;
    }

    public static boolean isMigrationPlaceholder(String address) {
        return address.endsWith(MIGRATION_DOMAIN);
    }
}
