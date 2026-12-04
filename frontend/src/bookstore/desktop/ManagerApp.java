package bookstore.desktop;

import javafx.application.Application;
import javafx.collections.FXCollections;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static bookstore.desktop.DesktopApp.*;
import static bookstore.desktop.Models.*;

public final class ManagerApp {
    record Bestseller(String title, long purchases, long rentals) {
        long copies() {
            return purchases + rentals;
        }
    }

    record Sales(List<Order> orders, long paidValue, List<Bestseller> bestsellers) {}

    private final DesktopApp app;
    private final Session session;
    private String inventoryQuery = "";
    private boolean includeTestBooks;

    ManagerApp(DesktopApp app, Session session) {
        this.app = app;
        this.session = session;
    }

    public static void main(String[] args) {
        Application.launch(DesktopApp.class, "manager");
    }

    List<Destination> destinations() {
        return List.of(new Destination("Orders", this::showOrders),
                new Destination("Inventory", () -> showInventory(null)),
                new Destination("Sales reports", this::showReports));
    }

    private void showOrders() {
        TableView<Order> orders = orderTable(true);
        ComboBox<Payment> payment = new ComboBox<>();
        payment.getItems().setAll(Payment.values());
        Label paymentLabel = new Label("Payment status");
        paymentLabel.setLabelFor(payment);
        var selected = orders.getSelectionModel().selectedItemProperty();
        selected.addListener((observable, previous, order) -> payment.setValue(order == null ? null : order.paymentStatus()));
        payment.disableProperty().bind(selected.isNull());

        Button update = primary("Update status", () -> {
            int index = orders.getSelectionModel().getSelectedIndex();
            String orderId = selected.get().id();
            Payment status = payment.getValue();
            app.perform("Updating payment…", () -> app.api.updatePayment(session, orderId, status), updated -> {
                orders.getItems().set(index, updated);
                orders.getSelectionModel().select(updated);
                app.tell("Payment status updated to " + updated.paymentStatus() + ".");
            });
        });
        update.disableProperty().bind(selected.isNull().or(payment.valueProperty().isNull()));
        Button view = button("View bill", () -> app.openOrder(session, selected.get().id(), this::showOrders));
        view.disableProperty().bind(selected.isNull());
        Runnable refresh = () -> app.perform("Loading orders…", () -> app.api.orders(session), orders.getItems()::setAll);
        app.showPage("Orders", "Select an order to view its bill or record its payment status.", orders,
                actions(paymentLabel, payment, update, view, button("Refresh", refresh)));
        refresh.run();
    }

    private void showInventory(String savedTitle) {
        TextField keyword = new TextField(inventoryQuery);
        keyword.setPromptText("Title or author");
        keyword.setAccessibleText("Search by title or author");
        HBox.setHgrow(keyword, Priority.ALWAYS);
        TableView<Book> books = bookTable();
        var fetched = FXCollections.<Book>observableArrayList();
        CheckBox testBooks = new CheckBox("Show test listings");
        testBooks.setSelected(includeTestBooks);
        Runnable filter = () -> books.getItems().setAll(fetched.stream()
                .filter(book -> includeTestBooks || !book.testListing()).toList());
        testBooks.setOnAction(event -> {
            includeTestBooks = testBooks.isSelected();
            filter.run();
        });
        Consumer<String> search = saved -> {
            String query = keyword.getText().strip();
            app.perform("Loading inventory…", () -> app.api.search(session, query), results -> {
                inventoryQuery = query;
                fetched.setAll(results);
                filter.run();
                if (saved != null) {
                    app.tell("Saved " + saved + ".");
                }
            });
        };
        keyword.setOnAction(event -> search.accept(null));
        Button edit = button("Edit selected book", () -> showBookForm(books.getSelectionModel().getSelectedItem()));
        edit.disableProperty().bind(books.getSelectionModel().selectedItemProperty().isNull());
        app.showPage("Inventory", "Search by title or author, add a book, or update an existing title.",
                actions(keyword, button("Search", () -> search.accept(null)), testBooks), books,
                actions(primary("Add book", () -> showBookForm(null)), edit));
        search.accept(savedTitle);
    }

    private void showBookForm(Book existing) {
        TextField title = new TextField(existing == null ? "" : existing.title());
        TextField author = new TextField(existing == null ? "" : existing.author());
        TextField buy = new TextField(existing == null ? "" : BigDecimal.valueOf(existing.priceCents(), 2).toPlainString());
        TextField rent = new TextField(existing == null ? "" : BigDecimal.valueOf(existing.rentalPriceCents(), 2).toPlainString());
        TextField copies = new TextField(existing == null ? "" : Integer.toString(existing.availableCopies()));
        buy.setPromptText("12.99");
        rent.setPromptText("3.99");
        copies.setPromptText("20");
        Button save = primary("Save book", () -> {
            String bookTitle = title.getText().strip();
            String bookAuthor = author.getText().strip();
            if (bookTitle.isEmpty() || bookAuthor.isEmpty()
                    || bookTitle.codePointCount(0, bookTitle.length()) > 200
                    || bookAuthor.codePointCount(0, bookAuthor.length()) > 160) {
                app.tell("Enter a title of up to 200 characters and an author of up to 160 characters.");
                return;
            }
            long buyCents;
            long rentCents;
            int available;
            try {
                buyCents = readPrice(buy.getText());
                rentCents = readPrice(rent.getText());
                available = Integer.parseInt(copies.getText().strip());
                if (available < 0 || available > 1_000_000) {
                    throw new NumberFormatException();
                }
            } catch (ArithmeticException | NumberFormatException exception) {
                app.tell("Enter prices from $0.01 to $1,000,000.00 and 0 to 1,000,000 copies.");
                return;
            }
            BookFields fields = new BookFields(bookTitle, bookAuthor, buyCents, rentCents, available);
            if (existing != null && fields.equals(existing.fields())) {
                app.tell("No changes to save.");
                return;
            }
            app.perform("Saving book…", () -> app.api.saveBook(session, existing, fields), book -> {
                inventoryQuery = "";
                showInventory(book.title());
            });
        });
        app.showPage(existing == null ? "Add a book" : "Edit book", "Prices are in US dollars.",
                form(new String[]{"Title", "Author", "Buy price", "Rent price", "Available copies"},
                        title, author, buy, rent, copies),
                actions(button("Back to inventory", () -> showInventory(null)), save));
    }

    private static long readPrice(String input) {
        String amount = input.strip();
        if (!amount.matches("[0-9]{1,7}(\\.[0-9]{1,2})?")) {
            throw new NumberFormatException();
        }
        long cents = new BigDecimal(amount).movePointRight(2).longValueExact();
        if (cents < 1 || cents > 100_000_000) {
            throw new NumberFormatException();
        }
        return cents;
    }

    private void showReports() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        DatePicker from = new DatePicker(today.minusDays(30));
        DatePicker through = new DatePicker(today);
        from.setEditable(false);
        through.setEditable(false);
        Label fromLabel = new Label("From");
        fromLabel.setLabelFor(from);
        Label throughLabel = new Label("Through");
        throughLabel.setLabelFor(through);
        Label totals = label("", "section-title");
        TableView<Order> orders = orderTable(true);
        TableView<Bestseller> bestsellers = table(List.of(), "No books ordered in this period",
                column("Title", Bestseller::title, 3), column("Purchases", Bestseller::purchases, 1),
                column("Rentals", Bestseller::rentals, 1), column("Total ordered", Bestseller::copies, 1));
        Runnable refresh = () -> {
            LocalDate first = from.getValue();
            LocalDate last = through.getValue();
            if (first == null || last == null || first.isAfter(last)) {
                app.tell("Choose a valid date range.");
                return;
            }
            app.perform("Loading sales report…", () -> sales(app.api.report(session, first, last)), report -> {
                totals.setText(report.orders().size() + " orders  ·  " + money(report.paidValue()) + " paid order value");
                orders.getItems().setAll(report.orders());
                bestsellers.getItems().setAll(report.bestsellers());
            });
        };
        app.showPage("Sales reports", "Rank books by copies ordered, including purchases and rentals, within the UTC date range.",
                actions(fromLabel, from, throughLabel, through, primary("Refresh report", refresh)),
                totals, orders, label("Best sellers", "section-title"), bestsellers);
        refresh.run();
    }

    static Sales sales(List<Order> orders) {
        Map<String, Bestseller> booksOrdered = new HashMap<>();
        long paidValue = 0;
        for (Order order : orders) {
            if (order.paymentStatus() == Payment.PAID) {
                paidValue += order.totalCents();
            }
            for (OrderLine line : order.items()) {
                long purchases = line.mode() == Mode.BUY ? line.quantity() : 0;
                long rentals = line.mode() == Mode.RENT ? line.quantity() : 0;
                booksOrdered.merge(line.bookId(), new Bestseller(line.title(), purchases, rentals),
                        (current, added) -> new Bestseller(current.title(),
                                current.purchases() + added.purchases(), current.rentals() + added.rentals()));
            }
        }
        var bestsellers = booksOrdered.values().stream()
                .sorted(Comparator.comparingLong(Bestseller::copies).reversed().thenComparing(Bestseller::title))
                .toList();
        return new Sales(orders, paidValue, bestsellers);
    }
}
