package bookstore.desktop;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.Serial;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static bookstore.desktop.Models.*;

final class BookStoreApi {
    private static final Gson JSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
    private final HttpClient http;
    private final URI users;
    private final URI books;
    private final URI orders;

    BookStoreApi() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build(),
                base("BOOKSTORE_USERS_URL", 8081), base("BOOKSTORE_BOOKS_URL", 8082),
                base("BOOKSTORE_ORDERS_URL", 8083));
    }

    BookStoreApi(HttpClient http, URI users, URI books, URI orders) {
        this.http = http;
        this.users = users;
        this.books = books;
        this.orders = orders;
    }

    Session login(String username, String password, Role role) {
        var response = json("POST", users.resolve("/api/sessions"), null,
                Map.of("username", username, "password", password), null);
        Session session = JSON.fromJson(response, Session.class);
        if (session.token() == null || session.token().isBlank() || session.user() == null || session.user().role() == null) {
            throw unreadableResponse();
        }
        if (session.user().role() != role) {
            logout(session);
            throw new Failure(403, "This account uses the " + session.user().role() + " login.");
        }
        return session;
    }

    Account register(String username, String password, String email) {
        var response = json("POST", users.resolve("/api/users"), null,
                Map.of("username", username, "password", password, "email", email), null);
        return read(response, "user", Account.class);
    }

    Account updateEmail(Session session, String email) {
        var response = json("PATCH", users.resolve("/api/users/me/email"), session, Map.of("email", email), null);
        return read(response, "user", Account.class);
    }

    void logout(Session session) {
        try {
            send("DELETE", users.resolve("/api/session"), session, null, null, "application/json");
        } catch (Failure error) {
            if (error.status() != 401) {
                throw error;
            }
        }
    }

    List<Book> search(Session session, String query) {
        return list(books, "/api/books?q=" + encode(query), session, "books", Book.class);
    }

    Book saveBook(Session session, Book existing, BookFields fields) {
        if (existing == null) {
            return read(json("POST", books.resolve("/api/books"), session, fields, null), "book", Book.class);
        }
        var changes = JSON.toJsonTree(fields).getAsJsonObject();
        var original = JSON.toJsonTree(existing.fields()).getAsJsonObject();
        changes.entrySet().removeIf(field -> field.getValue().equals(original.get(field.getKey())));
        if (changes.size() == 0) {
            return existing;
        }
        var response = json("PATCH", books.resolve("/api/books/" + encode(existing.id())), session, changes, null);
        return read(response, "book", Book.class);
    }

    List<Review> reviews(Session session, String bookId) {
        return list(books, "/api/books/" + encode(bookId) + "/reviews?", session, "reviews", Review.class);
    }

    Review saveReview(Session session, String bookId, int rating, String comment) {
        var response = json("PUT", books.resolve("/api/books/" + encode(bookId) + "/reviews/me"), session,
                Map.of("rating", rating, "comment", comment), null);
        return read(response, "review", Review.class);
    }

    Order checkout(Session session, List<CartLine> cart, String requestKey) {
        var items = cart.stream().map(line ->
                Map.of("book_id", line.book().id(), "mode", line.mode().name(), "quantity", line.quantity())).toList();
        var response = json("POST", orders.resolve("/api/orders"), session, Map.of("items", items), requestKey);
        Order order = read(response, "order", Order.class);
        if (order.id() == null || order.items().isEmpty()) {
            throw unreadableResponse();
        }
        return order;
    }

    List<Order> orders(Session session) {
        String path = session.user().role() == Role.CUSTOMER ? "/api/orders/mine?" : "/api/orders?";
        return list(orders, path, session, "orders", Order.class);
    }

    List<Order> report(Session session, LocalDate from, LocalDate through) {
        return list(orders, "/api/orders?include_items=1&from=" + from + "&through=" + through,
                session, "orders", Order.class);
    }

    Order order(Session session, String id) {
        var response = json("GET", orderUri(id, ""), session, null, null);
        return read(response, "order", Order.class);
    }

    Order updatePayment(Session session, String id, Payment payment) {
        var response = json("PATCH", orderUri(id, "/payment"), session, Map.of("payment_status", payment.name()), null);
        return read(response, "order", Order.class);
    }

    String bill(Session session, String id) {
        return send("GET", orderUri(id, "/bill"), session, null, null, "text/html");
    }

    private URI orderUri(String id, String suffix) {
        return orders.resolve("/api/orders/" + encode(id) + suffix);
    }

    private <T> List<T> list(URI service, String path, Session session, String field, Class<T> type) {
        List<T> results = new ArrayList<>();
        int offset = 0;
        String separator = path.endsWith("?") ? "" : "&";
        while (true) {
            URI uri = service.resolve(path + separator + "limit=50&offset=" + offset);
            JsonObject page = json("GET", uri, session, null, null);
            page.getAsJsonArray(field).forEach(row -> results.add(JSON.fromJson(row, type)));
            var next = page.get("next_offset");
            if (next == null || next.isJsonNull()) {
                return results;
            }
            int nextOffset = next.getAsInt();
            if (nextOffset <= offset) {
                throw new Failure(0, "The server returned an invalid next page.");
            }
            offset = nextOffset;
        }
    }

    private JsonObject json(String method, URI uri, Session session, Object body, String key) {
        String payload = send(method, uri, session, body, key, "application/json");
        try {
            var result = JSON.fromJson(payload, JsonObject.class);
            if (result != null) {
                return result;
            }
        } catch (JsonParseException ignored) {
            // Report an unreadable successful response without displaying its contents.
        }
        throw unreadableResponse();
    }

    private static <T> T read(JsonObject response, String field, Class<T> type) {
        var value = response.get(field);
        if (value == null || !value.isJsonObject()) {
            throw unreadableResponse();
        }
        return JSON.fromJson(value, type);
    }

    private static Failure unreadableResponse() {
        return new Failure(0, "The BookStore service returned an unreadable response.");
    }

    private String send(String method, URI uri, Session session, Object body, String key, String accept) {
        HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.noBody();
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(16)).header("Accept", accept);
        if (session != null) {
            request.header("Authorization", "Bearer " + session.token());
        }
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (body != null) {
            publisher = HttpRequest.BodyPublishers.ofString(JSON.toJson(body), StandardCharsets.UTF_8);
            request.header("Content-Type", "application/json");
        }
        try {
            var response = http.send(request.method(method, publisher).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return response.body();
            }
            throw new Failure(status, errorMessage(status, response.body()));
        } catch (IOException error) {
            throw new Failure(0, "Couldn't reach the BookStore service. Check that the backend is running and try again.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new Failure(0, "The BookStore request was interrupted. Try again.");
        }
    }

    private static String errorMessage(int status, String payload) {
        try {
            var response = JSON.fromJson(payload, JsonObject.class);
            if (response != null && response.has("error") && response.get("error").isJsonPrimitive()) {
                return response.get("error").getAsString();
            }
        } catch (JsonParseException ignored) {
            // Fall back to the HTTP status when an error response is not JSON.
        }
        return "The BookStore service returned HTTP " + status + ".";
    }

    private static URI base(String variable, int port) {
        return URI.create(System.getenv().getOrDefault(variable, "http://127.0.0.1:" + port));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static final class Failure extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final int status;

        Failure(int status, String message) {
            super(message);
            this.status = status;
        }

        int status() {
            return status;
        }
    }
}
