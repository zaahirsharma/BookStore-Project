package bookstore.desktop;

import bookstore.users.EmailAddress;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.GsonBuilder;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static bookstore.desktop.Models.*;

/** Exercises the HTTP client used by both JavaFX portals against the running backend. */
public final class DesktopIntegrationTest {
    public static void main(String[] args) {
        testEmailValidation();
        System.out.println("Shared email validation passed.");
        testShoppingCart();
        System.out.println("Cart quantities, stock limits, and catalog display rules passed.");
        testSalesReport();
        System.out.println("Best sellers and paid revenue calculations passed.");
        testSampleReview();
        System.out.println("Sample review response passed.");
        if (List.of(args).equals(List.of("--offline"))) {
            return;
        }
        testDesktopApi();
        System.out.println("Desktop REST integration passed.");
    }

    private static void testShoppingCart() {
        ShoppingCart cart = new ShoppingCart();
        Book emma = new Book("emma", "Emma", "Jane Austen", 1199, 349, 5);
        Book janeEyre = new Book("jane", "Jane Eyre", "Charlotte Brontë", 1499, 499, 1);
        var total = javafx.beans.binding.Bindings.createLongBinding(cart::estimate, cart.lines());
        equal(total.get(), 0L, "Empty initial total");
        require(cart.setQuantity(emma, Mode.BUY, 2), "Buy two copies directly");
        require(cart.setQuantity(emma, Mode.RENT, 3), "Rent remaining copies of same title");
        require(cart.setQuantity(janeEyre, Mode.BUY, 1), "Shop across multiple books");
        equal(total.get(), 4944L, "Live basket total");
        equal(cart.limit(emma, Mode.BUY), 2, "Purchases and rentals share available stock");
        require(!cart.setQuantity(emma, Mode.BUY, 3), "Reject adding copies beyond shared stock");
        equal(cart.copies(Mode.BUY), 3, "Purchase count");
        equal(cart.copies(Mode.RENT), 3, "Rental count");

        Book updatedEmma = new Book("emma", "Emma", "Jane Austen", 1299, 399, 1);
        cart.updateBooks(List.of(updatedEmma));
        equal(cart.quantity(updatedEmma, Mode.RENT), 3, "Stock refresh retains the selected rentals");
        equal(total.get(), 5294L, "Price refresh updates the total");
        require(cart.setQuantity(updatedEmma, Mode.RENT, 2), "Allow a reduction while quantities exceed refreshed stock");
        require(cart.setQuantity(updatedEmma, Mode.RENT, 0), "Zero removes a cart line");
        equal(cart.lines().size(), 2, "Removed rental line");
        require(!cart.setQuantity(updatedEmma, Mode.BUY, 3), "Refreshed stock caps purchases");
        cart.clear();
        equal(total.get(), 0L, "Checkout resets the basket total");
        Book plenty = new Book("plenty", "Plenty of copies", "An Author", 100, 50, 1000);
        require(cart.setQuantity(plenty, Mode.BUY, 99), "Maximum allowed purchase quantity");
        require(!cart.setQuantity(plenty, Mode.BUY, 100), "99-copy line limit");
        for (int index = 1; index < 50; index++) {
            require(cart.setQuantity(new Book("book-" + index, "Book " + index, "Author", 100, 50, 1), Mode.BUY, 1),
                    "Add distinct lines up to the order limit");
        }
        require(!cart.setQuantity(plenty, Mode.RENT, 1), "50-line order limit");
        require(cart.setQuantity(plenty, Mode.BUY, 98), "Existing lines remain editable at the order limit");

        require(new Book("smoke", "The <Story> 66d0766fad", "Writer 66d0766fad", 1399, 399, 0).testListing(),
                "Identify the smoke-test book in the screenshot");
        require(new Book("desktop", "A Tale & a Trial 933f006d", "Writer 933f006d", 1499, 499, 0).testListing(),
                "Identify the desktop-test book in the screenshot");
        cart.clear();
        Book soldOut = new Book("sold-out", "The <Story> 66d0766fad", "An Author", 1399, 399, 0);
        require(!soldOut.testListing(), "Keep actual out-of-stock books visible");
        require(!cart.setQuantity(soldOut, Mode.BUY, 1), "Out-of-stock books cannot be added");
    }

    private static void testSalesReport() {
        String date = "2026-12-04T12:00:00Z";
        var pending = new Order("pending", 1, "reader", Payment.PENDING, 2397, date, List.of(
                new OrderLine("emma", "Emma", Mode.BUY, 2, 999),
                new OrderLine("jane", "Jane Eyre", Mode.RENT, 1, 399)), null, null);
        var paid = new Order("paid", 1, "reader", Payment.PAID, 798, date, List.of(
                new OrderLine("emma", "Emma", Mode.RENT, 2, 399)), null, null);

        var report = ManagerApp.sales(List.of(pending, paid));
        equal(report.paidValue(), 798L, "Only paid orders contribute to revenue");
        equal(report.bestsellers(), List.of(
                new ManagerApp.Bestseller("Emma", 2, 2),
                new ManagerApp.Bestseller("Jane Eyre", 0, 1)),
                "Best sellers include pending purchases and rental-only titles");
        equal(report.bestsellers().getFirst().copies(), 4L, "Purchase and rental copies are counted together");
    }

    private static void testSampleReview() {
        var gson = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        Review sample = gson.fromJson("""
                {"user_id":null,"username":"Sample review","rating":5,"comment":"An example review."}
                """, Review.class);
        equal(sample.userId(), null, "Sample review has no customer account");
        equal(sample.username(), "Sample review", "Sample label is visible to readers");
    }

    private static void testEmailValidation() {
        String domain = "@example.test";
        String label = "b".repeat(63);
        String maxAddress = "a".repeat(64) + "@" + label + "." + label + "." + "c".repeat(61);
        equal(EmailAddress.normalize(" Reader.Name+ORDER@Sub.Example.test "), "reader.name+order@sub.example.test",
                "Canonical address");
        equal(EmailAddress.normalize(maxAddress), maxAddress, "254-character mailbox");
        equal(EmailAddress.normalize("customer@demo.bookstore.test"), "customer@demo.bookstore.test",
                "Demo account address format");
        require(EmailAddress.isMigrationPlaceholder("legacy-1@bookstore.invalid"), "Detect legacy placeholders");
        for (String bad : List.of("", "  ", "missing", "@example.test", ".a" + domain, "a..b" + domain,
                "a." + domain, "a b" + domain, "a@localhost", "a@-example.test", "a@example-.test",
                "a@example..test", "a@exam_ple.test", "a@" + "b".repeat(64) + ".test",
                "a".repeat(65) + domain, maxAddress + "c", "a@example.test\n", "K" + domain, "legacy@bookstore.invalid")) {
            try {
                EmailAddress.normalize(bad);
                throw new AssertionError("Accepted malformed email: " + bad);
            } catch (IllegalArgumentException expected) {
                equal(expected.getMessage(), EmailAddress.INVALID_MESSAGE, "Validation message");
            }
        }
    }

    private static void testDesktopApi() {
        BookStoreApi api = new BookStoreApi();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String username = "desktop_" + suffix;
        String password = "BookStore-Test123!";
        String address = "desktop+" + suffix + "@example.test";
        String managerPassword = System.getenv().getOrDefault("DEMO_MANAGER_PASSWORD", "admin");
        Session manager = api.login("admin", managerPassword, Role.MANAGER);
        try {
            fails(403, () -> api.login("admin", managerPassword, Role.CUSTOMER));
            fails(409, () -> api.register("Admin", password, address));
            fails(400, () -> api.register(username, password, ""));
            fails(400, () -> api.register(username, password, "missing-domain"));
            Account account = api.register(username, password, " " + address.toUpperCase(Locale.ROOT) + " ");
            equal(account.role(), Role.CUSTOMER, "Registration role");
            equal(account.email(), address, "Registration stores a canonical email");
            fails(409, () -> api.register(username + "_duplicate", password, address));
            fails(403, () -> api.login(username, password, Role.MANAGER));

            Session customer = api.login(username, password, Role.CUSTOMER);
            try {
                equal(customer.user().email(), address, "Fresh login reads the signup address");
                testOrders(api, manager, customer, suffix, password);
            } finally {
                api.logout(customer);
            }
            fails(401, () -> api.search(customer, suffix));
        } finally {
            api.logout(manager);
        }
    }

    private static void testOrders(BookStoreApi api, Session manager, Session customer, String suffix, String password) {
        String address = "updated+" + suffix + "@example.test";
        fails(400, () -> api.updateEmail(customer, "reader@example"));
        fails(403, () -> api.updateEmail(manager, address));

        String title = "A Tale & a Trial " + suffix;
        String author = "Writer " + suffix;
        BookFields fields = new BookFields(title, author, 1499, 499, 2);
        fails(403, () -> api.saveBook(customer, null, fields));
        Book created = api.saveBook(manager, null, fields);
        Book book = api.saveBook(manager, created, new BookFields(title, author, 1499, 499, 5));
        equal(book.availableCopies(), 5, "Inventory edit");
        equal(api.search(customer, title), List.of(book), "Title search with reserved URL character");
        equal(api.search(customer, author), List.of(book), "Author search");
        equal(api.saveReview(customer, book.id(), 4, "First review").rating(), 4, "Initial review");
        Review review = api.saveReview(customer, book.id(), 5, "Edited review");
        equal(api.reviews(manager, book.id()), List.of(review), "Edited review is visible");

        var mixedCart = List.of(new CartLine(book, Mode.BUY, 1), new CartLine(book, Mode.RENT, 2));
        String requestKey = UUID.randomUUID().toString();
        Order mixed = api.checkout(customer, mixedCart, requestKey);
        equal(mixed.totalCents(), 2497L, "Mixed checkout total");
        equal(mixed.items().size(), 2, "Purchase and rental line items");
        equal(mixed.paymentStatus(), Payment.PENDING, "Initial payment");
        equal(mixed.emailRecipient(), customer.user().email(), "First bill uses the signup email");
        require(List.of("QUEUED", "SENT").contains(mixed.emailStatus()), "First bill is queued or sent");
        equal(api.checkout(customer, mixedCart, requestKey).id(), mixed.id(), "Same checkout on retry");
        equal(api.search(customer, author).getFirst().availableCopies(), 2, "Stock decremented once");
        equal(api.orders(customer).stream().map(Order::id).toList(), List.of(mixed.id()), "Customer order history");
        String html = api.bill(manager, mixed.id());
        require(html.contains(mixed.id()) && html.contains("A Tale &amp; a Trial") && html.contains("$24.97"),
                "HTML bill contains the order ID, escaped title, and total");
        fails(403, () -> api.updatePayment(customer, mixed.id(), Payment.PAID));
        require(api.orders(manager).stream().anyMatch(order -> order.id().equals(mixed.id())), "Manager order list");
        equal(api.updatePayment(manager, mixed.id(), Payment.PAID).paymentStatus(), Payment.PAID, "Manager payment update");
        equal(api.order(customer, mixed.id()).paymentStatus(), Payment.PAID, "Customer sees payment update");
        LocalDate date = mixed.date();
        Order reported = api.report(manager, date, date).stream().filter(order -> order.id().equals(mixed.id()))
                .findFirst().orElseThrow(() -> new AssertionError("Paid order missing from sales report"));
        equal(reported.items(), mixed.items(), "Report includes ordered books for best sellers");

        equal(api.updateEmail(customer, " " + address.toUpperCase(Locale.ROOT) + " ").email(), address,
                "Accepted address saved by desktop API");
        fails(400, () -> api.updateEmail(customer, "reader..invalid@example.test"));
        Session freshLogin = api.login(customer.user().username(), password, Role.CUSTOMER);
        try {
            equal(freshLogin.user().email(), address, "Fresh desktop login reads saved address");
        } finally {
            api.logout(freshLogin);
        }

        var buy = List.of(new CartLine(book, Mode.BUY, 1));
        Order withEmail = api.checkout(customer, buy, UUID.randomUUID().toString());
        equal(withEmail.emailRecipient(), address, "Checkout picks up email saved after login");
        fails(400, () -> api.updateEmail(customer, " "));
        Order afterInvalidUpdate = api.checkout(customer, buy, UUID.randomUUID().toString());
        equal(afterInvalidUpdate.emailRecipient(), address, "Invalid update preserves the saved address");
        equal(api.order(customer, withEmail.id()).emailRecipient(), address, "Previous bill retains queued recipient");
        equal(api.order(customer, mixed.id()).emailRecipient(), customer.user().email(),
                "Existing bill retains the signup recipient");
        fails(409, () -> api.checkout(customer, buy, UUID.randomUUID().toString()));
    }

    private static void fails(int status, Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected HTTP " + status);
        } catch (BookStoreApi.Failure error) {
            equal(error.status(), status, "HTTP status for " + error.getMessage());
        }
    }

    private static void equal(Object actual, Object expected, String label) {
        require(Objects.equals(actual, expected), label + ". Expected " + expected + ", received " + actual);
    }

    private static void require(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
    }
}
