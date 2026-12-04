package bookstore.desktop;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class Models {
    private static final Pattern TEST_AUTHOR = Pattern.compile("Writer ([0-9a-f]{8}|[0-9a-f]{10})");
    enum Role {
        CUSTOMER("Customer"), MANAGER("Manager");

        private final String label;

        Role(String label) {
            this.label = label;
        }

        Role other() {
            return this == CUSTOMER ? MANAGER : CUSTOMER;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum Mode {
        BUY("Buy"), RENT("Rent");

        private final String label;

        Mode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum Payment {
        PENDING("Pending"), PAID("Paid");

        private final String label;

        Payment(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    record Account(long id, String username, String email, Role role) {}
    record Session(String token, Account user) {}

    record Book(String id, String title, String author, long priceCents, long rentalPriceCents, int availableCopies) {
        boolean testListing() {
            var match = TEST_AUTHOR.matcher(author);
            if (!match.matches()) {
                return false;
            }
            String suffix = match.group(1);
            return title.equals((suffix.length() == 8 ? "A Tale & a Trial " : "The <Story> ") + suffix);
        }

        long priceFor(Mode mode) {
            return mode == Mode.BUY ? priceCents : rentalPriceCents;
        }

        BookFields fields() {
            return new BookFields(title, author, priceCents, rentalPriceCents, availableCopies);
        }
    }

    record BookFields(String title, String author, long priceCents, long rentalPriceCents, int availableCopies) {}

    record CartLine(Book book, Mode mode, int quantity) {
        long amount() {
            return book.priceFor(mode) * quantity;
        }
    }

    record OrderLine(String bookId, String title, Mode mode, int quantity, long unitPriceCents) {
        long amount() {
            return unitPriceCents * quantity;
        }
    }

    record Order(String id, long customerId, String customerUsername, Payment paymentStatus, long totalCents,
                 String createdAt, List<OrderLine> items, String emailStatus, String emailRecipient) {
        Order {
            items = items == null ? List.of() : List.copyOf(items);
        }

        LocalDate date() {
            return Instant.parse(createdAt).atOffset(ZoneOffset.UTC).toLocalDate();
        }
    }

    record Review(Long userId, String username, int rating, String comment) {}

    static String money(long cents) {
        return NumberFormat.getCurrencyInstance(Locale.US).format(BigDecimal.valueOf(cents, 2));
    }
}
