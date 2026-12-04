package bookstore.desktop;

import bookstore.users.EmailAddress;
import javafx.application.Application;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Spinner;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import static bookstore.desktop.DesktopApp.*;
import static bookstore.desktop.Models.*;
import static bookstore.desktop.Models.Mode.BUY;
import static bookstore.desktop.Models.Mode.RENT;

public final class CustomerApp {
    private enum Sort {
        TITLE("Title", Comparator.comparing(Book::title, String.CASE_INSENSITIVE_ORDER)),
        BUY_PRICE("Buy price", Comparator.comparingLong(Book::priceCents).thenComparing(TITLE.comparator)),
        RENT_PRICE("Rent price", Comparator.comparingLong(Book::rentalPriceCents).thenComparing(TITLE.comparator));

        private final String label;
        private final Comparator<Book> comparator;

        Sort(String label, Comparator<Book> comparator) {
            this.label = label;
            this.comparator = comparator;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final DesktopApp app;
    private final Session session;
    private final ShoppingCart cart = new ShoppingCart();
    private String catalogQuery = "";
    private Sort catalogSort = Sort.TITLE;
    private boolean inStockOnly;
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
        keyword.setPromptText("Search by title or author");
        keyword.setAccessibleText("Search by title or author");
        HBox.setHgrow(keyword, Priority.ALWAYS);
        ObservableList<Book> fetched = FXCollections.observableArrayList();
        ListView<Book> books = collection(FXCollections.observableArrayList(), this::bookRow);
        Label results = label("", "description");
        books.setPlaceholder(label("No books match these filters.", "empty-state"));
        CheckBox available = new CheckBox("In stock only");
        available.setSelected(inStockOnly);
        ComboBox<Sort> sort = new ComboBox<>(FXCollections.observableArrayList(Sort.values()));
        sort.setValue(catalogSort);
        sort.setAccessibleText("Sort books by");
        Runnable filter = () -> {
            inStockOnly = available.isSelected();
            catalogSort = sort.getValue();
            List<Book> visible = fetched.stream()
                    .filter(book -> !book.testListing() && (!inStockOnly || book.availableCopies() > 0))
                    .sorted(catalogSort.comparator).toList();
            books.getItems().setAll(visible);
            results.setText(visible.size() == 1 ? "1 title" : visible.size() + " titles");
        };
        available.setOnAction(event -> filter.run());
        sort.setOnAction(event -> filter.run());
        Runnable search = () -> {
            String query = keyword.getText().strip();
            app.perform("Searching catalog…", () -> app.api.search(session, query), loaded -> {
                catalogQuery = query;
                if (!awaitingCheckout) {
                    cart.updateBooks(loaded);
                }
                fetched.setAll(loaded);
                filter.run();
            });
        };
        keyword.setOnAction(event -> search.run());
        Button clear = button("Clear", () -> {
            keyword.clear();
            search.run();
        });
        Label sortLabel = label("Sort by", "description");
        sortLabel.setLabelFor(sort);
        app.showPage("Find your next book", "Use + and − to adjust copies, or click the quantity to enter a number.",
                actions(keyword, primary("Search", search), clear),
                actions(results, space(), available, sortLabel, sort), books, cartBar());
        search.run();
    }

    private HBox bookRow(Book book) {
        String initial = book.title().substring(0, book.title().offsetByCodePoints(0, 1));
        Label jacket = label(initial.toUpperCase(java.util.Locale.ROOT), "book-jacket");
        jacket.getStyleClass().add("jacket-" + Math.floorMod(book.title().hashCode(), 4));
        Label title = bookTitle(book);
        Label author = label(book.author(), "book-author");
        author.setTooltip(new Tooltip(book.author()));
        Label stock = label("", book.availableCopies() == 0 ? "stock-empty" : "stock");
        stock.textProperty().bind(Bindings.createStringBinding(() -> {
            if (book.availableCopies() == 0) {
                return "Out of stock";
            }
            return book.availableCopies() <= cart.copies(book)
                    ? "All copies in cart" : book.availableCopies() + " in stock";
        }, cart.lines()));
        Button reviews = button("Reviews", () -> showReviews(book));
        reviews.getStyleClass().add("text-button");
        reviews.setAccessibleText("Read reviews for " + book.title());
        VBox details = new VBox(3, title, author, actions(stock, reviews));
        details.setMinWidth(0);
        HBox.setHgrow(details, Priority.ALWAYS);
        return surface("book-row", jacket, details, offer(book, BUY), offer(book, RENT));
    }

    private VBox offer(Book book, Mode mode) {
        Label price = label(mode + "  " + money(book.priceFor(mode)), "offer-price");
        VBox offer = new VBox(5, price, stepper(book, mode));
        offer.setAlignment(Pos.CENTER);
        offer.getStyleClass().add(mode == BUY ? "buy-offer" : "rent-offer");
        return offer;
    }

    private HBox stepper(Book book, Mode mode) {
        var quantity = Bindings.createIntegerBinding(() -> cart.quantity(book, mode), cart.lines());
        var limit = Bindings.createIntegerBinding(() -> cart.limit(book, mode), cart.lines());
        String target = (mode == BUY ? "purchase copy" : "rental copy") + " of " + book.title();
        Button minus = button("−", () -> cart.setQuantity(book, mode, quantity.get() - 1));
        Button count = button("", () -> setQuantity(book, mode, quantity.get(), Math.max(quantity.get(), limit.get())));
        Button plus = button("+", () -> cart.setQuantity(book, mode, quantity.get() + 1));
        count.textProperty().bind(quantity.asString());
        minus.disableProperty().bind(quantity.isEqualTo(0));
        plus.disableProperty().bind(quantity.greaterThanOrEqualTo(limit));
        count.disableProperty().bind(quantity.isEqualTo(0).and(limit.isEqualTo(0)));
        minus.setAccessibleText("Remove one " + target);
        count.setAccessibleText("Set " + mode.toString().toLowerCase(java.util.Locale.ROOT) + " quantity for " + book.title());
        count.setTooltip(new Tooltip("Enter a quantity"));
        plus.setAccessibleText("Add one " + target);
        HBox stepper = actions(minus, count, plus);
        stepper.getStyleClass().add("quantity-stepper");
        stepper.setDisable(awaitingCheckout);
        count.getStyleClass().add("quantity-value");
        return stepper;
    }

    private void setQuantity(Book book, Mode mode, int current, int maximum) {
        TextInputDialog dialog = new TextInputDialog(Integer.toString(current));
        dialog.initOwner(app.window());
        dialog.setTitle("Set quantity");
        dialog.setHeaderText(book.title() + " · " + mode);
        dialog.setContentText("Quantity (0–" + maximum + ")");
        var input = dialog.getEditor().textProperty();
        dialog.getDialogPane().lookupButton(ButtonType.OK).disableProperty().bind(
                Bindings.createBooleanBinding(() -> !input.get().matches("[0-9]{1,2}")
                        || Integer.parseInt(input.get()) > maximum, input));
        dialog.showAndWait().ifPresent(value -> cart.setQuantity(book, mode, Integer.parseInt(value)));
    }

    private HBox cartBar() {
        Label count = label("", "cart-count");
        count.textProperty().bind(Bindings.createStringBinding(() -> {
            int copies = cart.copies(BUY) + cart.copies(RENT);
            return copies == 1 ? "1 book in your cart" : copies + " books in your cart";
        }, cart.lines()));
        Label total = label("", "cart-bar-total");
        total.textProperty().bind(Bindings.createStringBinding(() -> money(cart.estimate()), cart.lines()));
        return surface("cart-bar", count, space(), total,
                primary(awaitingCheckout ? "Return to checkout" : "View cart", this::showCart));
    }

    private void showCart() {
        ListView<CartLine> items = collection(cart.lines(), this::cartRow);
        VBox empty = new VBox(8, label("Your cart is empty", "section-title"),
                label("Browse the catalog to add books to buy or rent.", "description"));
        empty.setAlignment(Pos.CENTER);
        items.setPlaceholder(empty);
        var invalidStock = Bindings.createBooleanBinding(() -> cart.lines().stream()
                .anyMatch(line -> cart.copies(line.book()) > line.book().availableCopies()), cart.lines());
        Label issue = label("Reduce the quantities for books with limited stock to continue.", "stock-empty");
        issue.setWrapText(true);
        if (awaitingCheckout) {
            issue.setVisible(false);
        } else {
            issue.visibleProperty().bind(invalidStock);
        }
        issue.managedProperty().bind(issue.visibleProperty());
        Button checkout = primary(awaitingCheckout ? "Retry checkout" : "Place order", this::checkout);
        var emptyCart = Bindings.isEmpty(cart.lines());
        checkout.disableProperty().bind(awaitingCheckout ? emptyCart : emptyCart.or(invalidStock));
        Button browse = button("Continue browsing", this::showCatalog);
        checkout.setMaxWidth(Double.MAX_VALUE);
        browse.setMaxWidth(Double.MAX_VALUE);
        Label copies = label("", "description");
        copies.textProperty().bind(Bindings.createStringBinding(
                () -> cart.copies(BUY) + " to buy  ·  " + cart.copies(RENT) + " to rent", cart.lines()));
        Label total = label("", "cart-total");
        total.textProperty().bind(Bindings.createStringBinding(() -> money(cart.estimate()), cart.lines()));
        VBox summary = new VBox(12, label("Order summary", "section-title"), copies,
                label("Estimated total", "description"), total, issue, checkout, browse);
        summary.getStyleClass().add("cart-summary");
        HBox layout = new HBox(14, items, summary);
        layout.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(items, Priority.ALWAYS);
        VBox.setVgrow(layout, Priority.ALWAYS);
        app.showPage("Your cart", awaitingCheckout
                ? "Retry checkout to confirm your previous submission. Quantities are held for that retry."
                : "Buy and rent in one order. Prices and stock are confirmed at checkout.", layout);
    }

    private HBox cartRow(CartLine line) {
        Book book = line.book();
        Label unitPrice = label(line.mode() + " · " + money(book.priceFor(line.mode())) + " each", "description");
        Label stock = label("Only " + book.availableCopies() + " available", "stock-empty");
        stock.visibleProperty().bind(Bindings.createBooleanBinding(
                () -> cart.copies(book) > book.availableCopies(), cart.lines()));
        stock.managedProperty().bind(stock.visibleProperty());
        VBox details = new VBox(4, bookTitle(book), unitPrice, stock);
        details.setMinWidth(0);
        HBox.setHgrow(details, Priority.ALWAYS);
        Button remove = button("Remove", () -> cart.setQuantity(book, line.mode(), 0));
        remove.getStyleClass().add("text-button");
        remove.setAccessibleText("Remove " + book.title() + " (" + line.mode() + ") from your cart");
        remove.setDisable(awaitingCheckout);
        return surface("cart-row", details, stepper(book, line.mode()), label(money(line.amount()), "offer-price"), remove);
    }

    private static Label bookTitle(Book book) {
        Label title = label(book.title(), "book-title");
        title.setTooltip(new Tooltip(book.title()));
        return title;
    }

    private static Region space() {
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        return space;
    }

    private static HBox surface(String style, javafx.scene.Node... children) {
        HBox row = actions(children);
        row.getStyleClass().add(style);
        return row;
    }

    private static <T> ListView<T> collection(ObservableList<T> rows, Function<T, Region> layout) {
        ListView<T> view = new ListView<>(rows);
        view.getStyleClass().add("shopping-list");
        VBox.setVgrow(view, Priority.ALWAYS);
        view.setCellFactory(ignored -> new ListCell<>() {
            {
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            }

            @Override
            protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    return;
                }
                Region content = layout.apply(item);
                content.prefWidthProperty().bind(widthProperty().subtract(12));
                setGraphic(content);
            }
        });
        return view;
    }

    private void checkout() {
        if (checkoutKey == null) {
            checkoutKey = UUID.randomUUID().toString();
        }
        String key = checkoutKey;
        List<CartLine> selected = List.copyOf(cart.lines());
        app.perform("Placing order…", () -> app.api.checkout(session, selected, key), order -> {
            cart.clear();
            checkoutKey = null;
            awaitingCheckout = false;
            app.showBill(session, order, this::showProfile);
        }, error -> {
            int status = error instanceof BookStoreApi.Failure failure ? failure.status() : 0;
            awaitingCheckout = status == 0 || status == 408 || status == 429 || status >= 500;
            if (!awaitingCheckout) {
                checkoutKey = null;
            }
            showCart();
            if (awaitingCheckout) {
                app.tell("Checkout couldn't be confirmed. Use Retry checkout to check the same order.");
            } else if (status == 409) {
                String message = error.getMessage();
                app.perform("Refreshing stock…", () -> app.api.search(session, ""), books -> {
                    cart.updateBooks(books);
                    app.tell(message);
                }, ignored -> app.tell(message));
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
        String notifications = EmailAddress.isMigrationPlaceholder(account.email())
                ? "Add an email in Email notifications" : account.email();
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
                reviews.getItems().removeIf(review -> Objects.equals(review.userId(), saved.userId()));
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
            loaded.stream().filter(review -> Objects.equals(review.userId(), session.user().id()))
                    .findFirst().ifPresent(review -> {
                        rating.getValueFactory().setValue(review.rating());
                        comment.setText(review.comment());
                    });
        });
    }
}
