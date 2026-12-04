package bookstore.desktop;

import bookstore.users.EmailAddress;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.concurrent.Worker;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.print.PrinterJob;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Control;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static bookstore.desktop.Models.*;

public final class DesktopApp extends Application {
    record Destination(String label, Runnable open) {}

    final BookStoreApi api = new BookStoreApi();
    private Session session;
    private Role loginRole;
    private Stage stage;
    private BorderPane frame;
    private Label status;

    @Override
    public void start(Stage primaryStage) {
        stage = primaryStage;
        frame = new BorderPane();
        Scene scene = new Scene(frame, 1140, 760);
        scene.getStylesheets().add(DesktopApp.class.getResource("desktop.css").toExternalForm());
        stage.setMinWidth(860);
        stage.setMinHeight(650);
        stage.setScene(scene);
        Role initialRole = getParameters().getRaw().contains("manager") ? Role.MANAGER : Role.CUSTOMER;
        showSignIn(initialRole, "");
        stage.show();
    }

    private void showSignIn(Role role, String name) {
        session = null;
        loginRole = role;
        frame.setLeft(null);
        showHeader();

        TextField username = new TextField(name);
        PasswordField password = new PasswordField();
        Button signIn = primary("Sign in", () -> {
            String enteredName = username.getText().strip();
            String enteredPassword = password.getText();
            if (enteredName.isBlank() || enteredPassword.isEmpty()) {
                tell("Enter your username and password.");
                return;
            }
            password.clear();
            perform("Signing in…", () -> api.login(enteredName, enteredPassword, role), this::enterWorkspace);
        });
        signIn.setDefaultButton(true);
        HBox buttons = actions(signIn, button(role.other() + " login", () -> showSignIn(role.other(), "")));
        if (role == Role.CUSTOMER) {
            buttons.getChildren().add(button("Create account", this::showRegistration));
        }
        showEntryForm(role + " sign in", "Enter your BookStore account details.",
                form(new String[]{"Username", "Password"}, username, password), buttons);
    }

    private void showRegistration() {
        TextField username = new TextField();
        PasswordField password = new PasswordField();
        TextField email = new TextField();
        email.setPromptText("you@example.com");
        Button submit = primary("Create account", () -> {
            String name = username.getText().strip();
            String secret = password.getText();
            String address = email.getText();
            if (name.isBlank() || secret.isEmpty()) {
                tell("Enter a username and password.");
                return;
            }
            perform("Creating account…", () -> api.register(name, secret, address), account -> {
                showSignIn(Role.CUSTOMER, account.username());
                tell("Account created. Sign in with your new password.");
            });
        });
        Label validation = emailValidation(email, submit);
        submit.setDefaultButton(true);
        showEntryForm("Create a customer account", "Choose a username and password and enter your email address.",
                form(new String[]{"Username", "Password", "Email address"}, username, password, email), validation,
                actions(button("Back to sign in", () -> showSignIn(Role.CUSTOMER, "")), submit));
    }

    private void showEntryForm(String title, String description, Node... content) {
        VBox card = page(title, description, content);
        card.getStyleClass().add("entry-card");
        card.setMaxSize(480, Region.USE_PREF_SIZE);
        BorderPane wrapper = new BorderPane(card);
        wrapper.setPadding(new Insets(24));
        frame.setCenter(wrapper);
    }

    private void enterWorkspace(Session signedIn) {
        session = signedIn;
        showHeader();
        List<Destination> destinations = switch (session.user().role()) {
            case CUSTOMER -> new CustomerApp(this, session).destinations();
            case MANAGER -> new ManagerApp(this, session).destinations();
        };
        VBox nav = new VBox(8);
        nav.getStyleClass().add("navigation");
        nav.setAccessibleText(session.user().role() + " navigation");
        for (Destination destination : destinations) {
            Button link = button(destination.label(), destination.open());
            link.getStyleClass().add("nav-link");
            link.setMaxWidth(Double.MAX_VALUE);
            nav.getChildren().add(link);
        }
        frame.setLeft(nav);
        destinations.getFirst().open().run();
    }

    private void logout() {
        Session current = session;
        perform("Signing out…", () -> {
            api.logout(current);
            return current.user().role();
        }, role -> showSignIn(role, ""));
    }

    Account currentAccount() {
        return session.user();
    }

    private void showEmailNotifications() {
        String currentEmail = currentAccount().email();
        boolean needsEmail = EmailAddress.isMigrationPlaceholder(currentEmail);
        TextField email = new TextField(needsEmail ? "" : currentEmail);
        email.setPromptText("you@example.com");
        GridPane fields = form(new String[]{"Email address"}, email);
        fields.setMaxWidth(480);
        Button save = primary("Save settings", () -> {
            Session current = session;
            String address = email.getText();
            perform("Saving email settings…", () -> api.updateEmail(current, address), account -> {
                session = new Session(current.token(), account);
                showEmailNotifications();
                tell("Future bills will be sent to " + account.email() + ".");
            });
        });
        Label validation = emailValidation(email, save);
        save.setDefaultButton(true);
        showPage("Email notifications", needsEmail
                        ? "Enter an email address to receive bills for future orders."
                        : "Update the email address for future order bills.",
                fields, validation, actions(save));
    }

    private static Label emailValidation(TextField email, Button submit) {
        Label validation = label("", "status");
        validation.setWrapText(true);
        validation.managedProperty().bind(validation.visibleProperty());
        validation.visibleProperty().bind(validation.textProperty().isNotEmpty());
        Runnable validate = () -> {
            try {
                EmailAddress.normalize(email.getText());
                validation.setText("");
                submit.setDisable(false);
            } catch (IllegalArgumentException invalid) {
                validation.setText(email.getText().isEmpty() ? "" : invalid.getMessage());
                submit.setDisable(true);
            }
        };
        email.textProperty().addListener((observable, previous, typed) -> validate.run());
        validate.run();
        return validation;
    }

    private void showHeader() {
        Role role = session == null ? loginRole : session.user().role();
        stage.setTitle("BookStore · " + role);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bar = actions(label("BookStore", "brand"), label(role.toString(), "header-role"), spacer);
        bar.getStyleClass().add("header");
        if (session != null) {
            bar.getChildren().add(label(session.user().username(), "header-user"));
            if (role == Role.CUSTOMER) {
                bar.getChildren().add(button("Email notifications", this::showEmailNotifications));
            }
            bar.getChildren().add(button("Log out", this::logout));
        }
        frame.setTop(bar);
    }

    <T> void perform(String progress, Supplier<T> task, Consumer<T> success) {
        perform(progress, task, success, error -> tell(error instanceof BookStoreApi.Failure
                ? error.getMessage() : "The BookStore service returned an unexpected response."));
    }

    <T> void perform(String progress, Supplier<T> task, Consumer<T> success, Consumer<Throwable> failure) {
        tell(progress);
        contentDisabled(true);
        CompletableFuture.supplyAsync(task, Thread::startVirtualThread).whenComplete((result, error) ->
                Platform.runLater(() -> {
                    contentDisabled(false);
                    status.setVisible(false);
                    if (error == null) {
                        success.accept(result);
                        return;
                    }
                    Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                    if (session != null && cause instanceof BookStoreApi.Failure apiError && apiError.status() == 401) {
                        showSignIn(session.user().role(), "");
                        tell("Your session has ended. Sign in again.");
                    } else {
                        failure.accept(cause);
                    }
                }));
    }

    private void contentDisabled(boolean disabled) {
        frame.getCenter().setDisable(disabled);
        frame.getTop().setDisable(disabled);
        if (frame.getLeft() != null) {
            frame.getLeft().setDisable(disabled);
        }
    }

    void showPage(String title, String description, Node... content) {
        frame.setCenter(page(title, description, content));
    }

    Window window() {
        return stage;
    }

    private VBox page(String title, String description, Node... content) {
        status = label("", "status");
        status.setWrapText(true);
        status.setVisible(false);
        status.managedProperty().bind(status.visibleProperty());
        Label heading = label(title, "page-title");
        Label subtitle = label(description, "description");
        subtitle.setWrapText(true);
        VBox page = new VBox(14, heading, subtitle, status);
        page.getStyleClass().add("page");
        page.getChildren().addAll(content);
        return page;
    }

    void tell(String message) {
        status.setText(message);
        status.setVisible(true);
    }

    void openOrder(Session current, String id, Runnable back) {
        perform("Loading order…", () -> api.order(current, id), order -> showBill(current, order, back));
    }

    void showBill(Session current, Order order, Runnable back) {
        TableView<OrderLine> items = table(order.items(), "No items on this order",
                column("Title", OrderLine::title, 2),
                column("Type", OrderLine::mode, 0.8),
                column("Quantity", OrderLine::quantity, 0.8),
                priceColumn("Unit price", OrderLine::unitPriceCents, 0.9),
                priceColumn("Amount", OrderLine::amount, 0.9));
        boolean manager = current.user().role() == Role.MANAGER;
        HBox buttons = actions(button("Back", back),
                button("Open HTML bill", () -> loadBill(current, order.id(), false)));
        if (manager) {
            buttons.getChildren().add(button("Print bill", () -> loadBill(current, order.id(), true)));
        }
        String email = switch (order.emailStatus() == null ? "" : order.emailStatus()) {
            case "SENT" -> "Bill emailed to " + order.emailRecipient();
            case "QUEUED" -> "Bill email queued for " + order.emailRecipient();
            default -> "No email was queued for this bill.";
        };
        buttons.getChildren().add(button("Refresh bill status", () -> openOrder(current, order.id(), back)));
        showPage("Order bill", "Order " + order.id() + " · " + order.date() + " UTC · " + order.paymentStatus(),
                items, label("Total due  " + money(order.totalCents()), "section-title"), label(email, "description"),
                buttons);
    }

    private void loadBill(Session current, String orderId, boolean print) {
        perform("Loading HTML bill…", () -> api.bill(current, orderId),
                html -> showBillPreview(orderId, html, current.user().role() == Role.MANAGER, print));
    }

    private void showBillPreview(String orderId, String html, boolean canPrint, boolean printImmediately) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle("BookStore bill");
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        WebView view = new WebView();
        view.setPrefSize(720, 485);
        view.getEngine().setJavaScriptEnabled(false);
        Label feedback = label("", "description");
        feedback.setWrapText(true);
        Button save = button("Save HTML", () -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Save BookStore bill");
            chooser.setInitialFileName("bill-" + orderId + ".html");
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("HTML document", "*.html"));
            var file = chooser.showSaveDialog(dialog.getDialogPane().getScene().getWindow());
            if (file != null) {
                try {
                    Files.writeString(file.toPath(), html);
                    feedback.setText("Saved " + file.getName() + ".");
                } catch (IOException error) {
                    feedback.setText("The bill couldn't be saved to that location.");
                }
            }
        });
        HBox buttons = actions(save);
        if (canPrint) {
            Button print = button("Print", () -> {
                PrinterJob job = PrinterJob.createPrinterJob();
                if (job == null) {
                    feedback.setText("No printer is available on this computer.");
                } else if (job.showPrintDialog(dialog.getDialogPane().getScene().getWindow())) {
                    view.getEngine().print(job);
                    feedback.setText(job.endJob() ? "Bill sent to the printer." : "The bill couldn't be printed.");
                } else {
                    job.cancelJob();
                }
            });
            print.disableProperty().bind(view.getEngine().getLoadWorker().stateProperty().isNotEqualTo(Worker.State.SUCCEEDED));
            if (printImmediately) {
                view.getEngine().getLoadWorker().stateProperty().addListener((observable, before, state) -> {
                    if (state == Worker.State.SUCCEEDED) {
                        Platform.runLater(() -> {
                            if (dialog.isShowing()) {
                                print.fire();
                            }
                        });
                    }
                });
            }
            buttons.getChildren().add(print);
        }
        dialog.getDialogPane().setContent(new VBox(10, view, buttons, feedback));
        dialog.show();
        view.getEngine().loadContent(html, "text/html");
    }

    static TableView<Book> bookTable() {
        TableColumn<Book, Integer> stock = column("Availability", Book::availableCopies, 1.1);
        stock.setCellFactory(ignored -> new TableCell<>() {
            private final Label badge = new Label();

            @Override
            protected void updateItem(Integer amount, boolean empty) {
                super.updateItem(amount, empty);
                if (empty || amount == null) {
                    setGraphic(null);
                    return;
                }
                badge.setText(amount == 0 ? "Out of stock" : amount + " in stock");
                badge.getStyleClass().setAll("label", amount == 0 ? "stock-empty" : "stock");
                setGraphic(badge);
            }
        });
        return table(List.of(), "No books found",
                column("Title", Book::title, 2),
                column("Author", Book::author, 1.5),
                priceColumn("Buy price", Book::priceCents, 0.8),
                priceColumn("Rent price", Book::rentalPriceCents, 0.8),
                stock);
    }

    static TableView<Order> orderTable(boolean includeCustomer) {
        TableView<Order> orders = table(List.of(), "No orders to display",
                column("Order ID", Order::id, 3),
                column("Date (UTC)", Order::date, 1),
                column("Payment", Order::paymentStatus, 0.8),
                priceColumn("Total", Order::totalCents, 0.8));
        if (includeCustomer) {
            orders.getColumns().add(1, column("Customer", Order::customerUsername, 1));
        }
        return orders;
    }

    @SafeVarargs
    static <T> TableView<T> table(List<T> rows, String emptyMessage, TableColumn<T, ?>... columns) {
        TableView<T> table = new TableView<>();
        table.getItems().setAll(rows);
        for (TableColumn<T, ?> column : columns) {
            table.getColumns().add(column);
        }
        table.setPlaceholder(new Label(emptyMessage));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPrefHeight(240);
        table.setMinHeight(100);
        VBox.setVgrow(table, Priority.ALWAYS);
        return table;
    }

    static <T, V> TableColumn<T, V> column(String name, Function<T, V> value, double width) {
        TableColumn<T, V> column = new TableColumn<>(name);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        column.setMinWidth(60);
        column.setPrefWidth(width * 100);
        return column;
    }

    private static <T> TableColumn<T, Long> priceColumn(String name, Function<T, Long> cents, double width) {
        TableColumn<T, Long> column = column(name, cents, width);
        column.setCellFactory(ignored -> new TableCell<>() {
            @Override
            protected void updateItem(Long amount, boolean empty) {
                super.updateItem(amount, empty);
                setText(empty || amount == null ? null : money(amount));
            }
        });
        return column;
    }

    static HBox actions(Node... controls) {
        HBox actions = new HBox(10, controls);
        actions.setAlignment(Pos.CENTER_LEFT);
        return actions;
    }

    static GridPane form(String[] labels, Control... fields) {
        GridPane form = new GridPane();
        form.setHgap(16);
        form.setVgap(12);
        for (int index = 0; index < fields.length; index++) {
            Label label = new Label(labels[index]);
            label.setLabelFor(fields[index]);
            fields[index].setMaxWidth(Double.MAX_VALUE);
            GridPane.setHgrow(fields[index], Priority.ALWAYS);
            form.addRow(index, label, fields[index]);
        }
        return form;
    }

    static Label label(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    static Button button(String title, Runnable action) {
        Button button = new Button(title);
        button.setOnAction(event -> action.run());
        return button;
    }

    static Button primary(String title, Runnable action) {
        Button button = button(title, action);
        button.getStyleClass().add("primary");
        return button;
    }
}
