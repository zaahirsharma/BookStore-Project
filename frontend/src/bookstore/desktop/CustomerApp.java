package bookstore.desktop;

import javafx.application.Application;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static bookstore.desktop.DesktopApp.*;
import static bookstore.desktop.Models.*;
import static bookstore.desktop.Models.Mode.BUY;
import static bookstore.desktop.Models.Mode.RENT;

public final class CustomerApp {
    private final DesktopApp app;
    private final Session session;
    private final List<CartLine> cart = new ArrayList<>();
    private String catalogQuery = "";
    private String checkoutKey;
    private boolean awaitingCheckout;

    CustomerApp(DesktopApp app, Session session) {
        this.app = app;
        this.session = session;
    }

    public static void main(String[] args) {
        Application.launch(DesktopApp.class, "customer");
    }

    List<Destination> destinations() {
        return List.of(new Destination("Catalog", this::showCatalog),
                new Destination("Cart", this::showCart),
                new Destination("Profile & orders", this::showProfile));
    }

    private void showCatalog() {
        TextField keyword = new TextField(catalogQuery);
        keyword.setPromptText("Title or author");
        keyword.setAccessibleText("Search by title or author");
        HBox.setHgrow(keyword, Priority.ALWAYS);
        TableView<Book> books = bookTable();
        Runnable search = () -> {
            catalogQuery = keyword.getText();
            String query = catalogQuery;
            app.perform("Searching catalog…", () -> app.api.search(session, query), books.getItems()::setAll);
        };
        keyword.setOnAction(event -> search.run());

        Spinner<Integer> quantity = new Spinner<>(1, 99, 1);
        quantity.setPrefWidth(76);
        Label quantityLabel = new Label("Quantity");
        quantityLabel.setLabelFor(quantity);
        var selected = books.getSelectionModel().selectedItemProperty();
        Button buy = primary("Add to buy", () -> addToCart(selected.get(), BUY, quantity.getValue()));
        Button rent = button("Add to rent", () -> addToCart(selected.get(), RENT, quantity.getValue()));
        Button reviews = button("View reviews", () -> showReviews(selected.get()));
        buy.disableProperty().bind(selected.isNull());
        rent.disableProperty().bind(selected.isNull());
        reviews.disableProperty().bind(selected.isNull());
        app.showPage("Book catalog", "Search by title or author. Select a book to buy, rent, or review.",
                actions(keyword, button("Search", search)), books,
                actions(quantityLabel, quantity, buy, rent, reviews));
        search.run();
    }

    private void addToCart(Book book, Mode mode, int quantity) {
        if (awaitingCheckout) {
            app.tell("Open the cart and retry your pending checkout before changing the selection.");
            return;
        }
        int alreadyInCart = cart.stream().filter(line -> line.book().id().equals(book.id()))
                .mapToInt(CartLine::quantity).sum();
        if (alreadyInCart + quantity > book.availableCopies()) {
            app.tell("There are " + book.availableCopies() + " copies in stock and " + alreadyInCart + " in your cart.");
            return;
        }
        for (int index = 0; index < cart.size(); index++) {
            CartLine line = cart.get(index);
            if (line.book().id().equals(book.id()) && line.mode() == mode) {
                int totalQuantity = line.quantity() + quantity;
                if (totalQuantity > 99) {
                    app.tell("Each cart line can contain up to 99 copies.");
                    return;
                }
                cart.set(index, new CartLine(book, mode, totalQuantity));
                app.tell("Cart updated for " + book.title() + ".");
                return;
            }
        }
        if (cart.size() >= 50) {
            app.tell("The cart can contain up to 50 lines.");
            return;
        }
        cart.add(new CartLine(book, mode, quantity));
        app.tell("Added " + book.title() + " to your cart.");
    }

    private void showCart() {
        TableView<CartLine> items = cartTable(cart);
        Button remove = button("Remove selected", () -> {
            cart.remove(items.getSelectionModel().getSelectedItem());
            showCart();
        });
        if (awaitingCheckout) {
            remove.setDisable(true);
        } else {
            remove.disableProperty().bind(items.getSelectionModel().selectedItemProperty().isNull());
        }
        Button checkout = primary(awaitingCheckout ? "Retry checkout" : "Place order", this::checkout);
        checkout.setDisable(cart.isEmpty());
        long estimate = cart.stream().mapToLong(CartLine::amount).sum();
        String description = awaitingCheckout
                ? "Retry to confirm the result of your previous checkout. Your selection is saved for this retry."
                : "Purchases and rentals are submitted together. Prices and stock are confirmed at checkout.";
        app.showPage("Cart", description, items, label("Estimated total  " + money(estimate), "section-title"),
                actions(button("Continue browsing", this::showCatalog), remove, checkout));
    }

    private void checkout() {
        if (checkoutKey == null) {
            checkoutKey = UUID.randomUUID().toString();
        }
        String key = checkoutKey;
        List<CartLine> selected = List.copyOf(cart);
        app.perform("Placing order…", () -> app.api.checkout(session, selected, key), order -> {
            cart.clear();
            checkoutKey = null;
            awaitingCheckout = false;
            app.showBill(session, order, this::showProfile);
        }, error -> {
            if (error instanceof BookStoreApi.Failure failure) {
                int status = failure.status();
                awaitingCheckout = status == 0 || status == 408 || status == 429 || status >= 500;
            } else {
                awaitingCheckout = true;
            }
            if (!awaitingCheckout) {
                checkoutKey = null;
            }
            showCart();
            if (awaitingCheckout) {
                app.tell("Checkout couldn't be confirmed. Use Retry checkout to check the same order.");
            } else {
                app.tell(error.getMessage());
            }
        });
    }

    private void showProfile() {
        TableView<Order> orders = orderTable(false);
        var selected = orders.getSelectionModel().selectedItemProperty();
        Button bill = button("View bill", () -> app.openOrder(session, selected.get().id(), this::showProfile));
        bill.disableProperty().bind(selected.isNull());
        Runnable refresh = () -> app.perform("Loading order history…", () -> app.api.orders(session), orders.getItems()::setAll);
        Account account = app.currentAccount();
        String notifications = account.email() == null ? "Bill emails off" : account.email();
        app.showPage("Profile & orders", account.username() + " · " + notifications,
                label("Order history", "section-title"), orders, actions(bill, button("Refresh", refresh)));
        refresh.run();
    }

    private void showReviews(Book book) {
        TableView<Review> reviews = table(List.of(), "No reviews yet",
                column("Reader", Review::username, 1),
                column("Rating", review -> review.rating() + " / 5", 0.8),
                column("Review", Review::comment, 4));
        Spinner<Integer> rating = new Spinner<>(1, 5, 5);
        TextArea comment = new TextArea();
        comment.setPrefRowCount(2);
        comment.setWrapText(true);
        Button save = primary("Save review", () -> {
            String text = comment.getText().strip();
            if (text.isEmpty() || text.codePointCount(0, text.length()) > 1000) {
                app.tell("Enter a review of 1 to 1000 characters.");
                return;
            }
            int stars = rating.getValue();
            app.perform("Saving review…", () -> app.api.saveReview(session, book.id(), stars, text), saved -> {
                reviews.getItems().removeIf(review -> review.userId() == saved.userId());
                reviews.getItems().addFirst(saved);
                app.tell("Review saved.");
            });
        });
        var selected = reviews.getSelectionModel().selectedItemProperty();
        Button read = button("Read selected review", () -> {
            Review review = selected.get();
            TextArea fullReview = new TextArea(review.comment());
            fullReview.setEditable(false);
            fullReview.setWrapText(true);
            fullReview.setPrefRowCount(6);
            Dialog<Void> dialog = new Dialog<>();
            dialog.initOwner(reviews.getScene().getWindow());
            dialog.setTitle("Review by " + review.username());
            dialog.setHeaderText(review.rating() + " / 5");
            dialog.getDialogPane().setContent(fullReview);
            dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
            dialog.show();
        });
        read.disableProperty().bind(selected.isNull());
        app.showPage("Book reviews", book.title() + " · " + book.author(), reviews,
                form(new String[]{"Your rating (1–5)", "Your review"}, rating, comment),
                actions(button("Back to catalog", this::showCatalog), read, save));
        app.perform("Loading reviews…", () -> app.api.reviews(session, book.id()), loaded -> {
            reviews.getItems().setAll(loaded);
            loaded.stream().filter(review -> review.userId() == session.user().id()).findFirst().ifPresent(review -> {
                rating.getValueFactory().setValue(review.rating());
                comment.setText(review.comment());
            });
        });
    }
}
