package bookstore.users;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.mindrot.jbcrypt.BCrypt;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public final class UserServer {
    private static final int BCRYPT_COST = 11;
    private static final int MAX_BODY = 8192;
    private static final String DEMO_MANAGER = "admin";
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_.-]{3,32}");
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) ([A-Za-z0-9_-]{43})");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final UserStore store;
    private final String dummyPasswordHash = BCrypt.hashpw("unused-login-fallback", BCrypt.gensalt(BCRYPT_COST));

    private UserServer(UserStore store) {
        this.store = store;
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var store = new UserStore(env.get("USER_DB_URL"), env.get("USER_DB_USER"), env.get("USER_DB_PASSWORD"));
        var app = new UserServer(store);
        app.seed("customer", "customer@demo.bookstore.test", "CUSTOMER", env.get("DEMO_CUSTOMER_PASSWORD"));
        app.seed(DEMO_MANAGER, "admin@demo.bookstore.test", "MANAGER", env.get("DEMO_MANAGER_PASSWORD"));
        var server = HttpServer.create(new InetSocketAddress(Integer.parseInt(env.getOrDefault("PORT", "8080"))), 64);
        server.createContext("/", app::handle);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("BookStore user API listening on " + server.getAddress().getPort());
    }

    private void seed(String name, String email, String role, String password) throws SQLException {
        if (password != null) {
            var existing = store.findCredentials(name);
            if (existing != null) {
                if (!existing.account().role().equals(role)) {
                    System.err.println("Skipped demo account " + name + " because the username belongs to another role.");
                }
                return;
            }
            boolean demoDefault = name.equals(DEMO_MANAGER) && password.equals("admin");
            if ((!demoDefault && password.length() < 8) || !validPasswordSize(password)) {
                throw new IllegalArgumentException("Custom demo password for " + name
                        + " must be at least 8 characters and at most 72 UTF-8 bytes");
            }
            store.seedAccount(name, EmailAddress.normalize(email), role, hashPassword(password));
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            switch (exchange.getRequestURI().getRawPath()) {
                case "/health" -> {
                    requireMethod(exchange, "GET");
                    store.checkConnection();
                    send(exchange, 200, Map.of("status", "ok"));
                }
                case "/api/users" -> {
                    requireMethod(exchange, "POST");
                    register(exchange);
                }
                case "/api/users/me/email" -> {
                    requireMethod(exchange, "PATCH");
                    changeEmail(exchange);
                }
                case "/api/sessions" -> {
                    requireMethod(exchange, "POST");
                    login(exchange);
                }
                case "/api/session" -> session(exchange);
                default -> throw new ApiError(404, "Route not found");
            }
        } catch (ApiError error) {
            send(exchange, error.status, Map.of("error", error.getMessage()));
        } catch (SQLException error) {
            System.err.println("MySQL user API error: " + error.getSQLState());
            send(exchange, 503, Map.of("error", "User database temporarily unavailable"));
        } finally {
            exchange.close();
        }
    }

    private void register(HttpExchange exchange) throws IOException, SQLException {
        JsonNode body = readBody(exchange, Set.of("username", "password", "email"));
        String username = body.path("username").asText().strip();
        String password = body.path("password").asText();
        if (!USERNAME.matcher(username).matches()) {
            throw new ApiError(400, "Username must be 3–32 letters, digits, periods, underscores, or hyphens");
        }
        if (username.equalsIgnoreCase(DEMO_MANAGER)) {
            throw new ApiError(409, "Username is reserved");
        }
        if (password.length() < 8 || !validPasswordSize(password)) {
            throw new ApiError(400, "Password must be at least 8 characters and at most 72 UTF-8 bytes");
        }
        String email = requireEmail(body);
        UserStore.Account account;
        try {
            account = store.createCustomer(username.toLowerCase(Locale.ROOT), email, hashPassword(password));
        } catch (SQLException error) {
            if (error.getErrorCode() == 1062) {
                throw new ApiError(409, "Username or email is already registered");
            }
            throw error;
        }
        send(exchange, 201, Map.of("user", account));
    }

    private void changeEmail(HttpExchange exchange) throws IOException, SQLException {
        var account = requireAccount(sessionHash(exchange));
        if (!account.role().equals("CUSTOMER")) {
            throw new ApiError(403, "Email notifications are available to customer accounts");
        }
        String email = requireEmail(readBody(exchange, Set.of("email")));
        try {
            send(exchange, 200, Map.of("user", store.updateEmail(account, email)));
        } catch (SQLException error) {
            if (error.getErrorCode() == 1062) {
                throw new ApiError(409, "Email is already connected to an account");
            }
            throw error;
        }
    }

    private static String requireEmail(JsonNode body) {
        try {
            return EmailAddress.normalize(body.path("email").asText());
        } catch (IllegalArgumentException error) {
            throw new ApiError(400, error.getMessage());
        }
    }

    private void login(HttpExchange exchange) throws IOException, SQLException {
        JsonNode body = readBody(exchange, Set.of("username", "password"));
        String username = body.path("username").asText().strip();
        String password = body.path("password").asText();
        if (!USERNAME.matcher(username).matches() || password.isEmpty() || !validPasswordSize(password)) {
            throw new ApiError(401, "Invalid username or password");
        }

        var credentials = store.findCredentials(username);
        String passwordHash = credentials == null ? dummyPasswordHash : credentials.passwordHash();
        if (!BCrypt.checkpw(password, passwordHash) || credentials == null) {
            throw new ApiError(401, "Invalid username or password");
        }

        byte[] randomBytes = new byte[32];
        RANDOM.nextBytes(randomBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        store.createSession(credentials.account().id(), tokenHash(token));
        send(exchange, 201, Map.of("token", token, "user", credentials.account()));
    }

    private void session(HttpExchange exchange) throws IOException, SQLException {
        String method = exchange.getRequestMethod();
        if (!method.equals("GET") && !method.equals("DELETE")) {
            exchange.getResponseHeaders().set("Allow", "GET, DELETE");
            throw new ApiError(405, "Method not allowed");
        }
        byte[] hash = sessionHash(exchange);
        if (method.equals("DELETE")) {
            if (!store.deleteSession(hash)) {
                throw new ApiError(401, "Session is invalid");
            }
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        send(exchange, 200, Map.of("user", requireAccount(hash)));
    }

    private UserStore.Account requireAccount(byte[] hash) throws SQLException {
        var account = store.findSession(hash);
        if (account == null) {
            throw new ApiError(401, "Session is invalid");
        }
        return account;
    }

    private static byte[] sessionHash(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        var bearer = BEARER.matcher(header == null ? "" : header);
        if (!bearer.matches()) {
            throw new ApiError(401, "Valid authentication token required");
        }
        return tokenHash(bearer.group(1));
    }

    private static JsonNode readBody(HttpExchange exchange, Set<String> fields) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            throw new ApiError(415, "Content-Type must be application/json");
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) {
            throw new ApiError(413, "Request body is too large");
        }
        JsonNode body;
        try {
            body = JSON.readTree(bytes);
        } catch (JsonProcessingException error) {
            throw new ApiError(400, "A valid JSON object is required");
        }
        if (body == null || !body.isObject() || body.size() != fields.size()
                || fields.stream().anyMatch(field -> !body.path(field).isTextual())) {
            throw new ApiError(400, "Expected string fields: " + String.join(", ", fields.stream().sorted().toList()));
        }
        return body;
    }

    private static boolean validPasswordSize(String password) {
        var encoder = StandardCharsets.UTF_8.newEncoder();
        return !password.contains("\0") && encoder.canEncode(password)
                && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private static String hashPassword(String password) {
        return BCrypt.hashpw(password, BCrypt.gensalt(BCRYPT_COST));
    }

    private static byte[] tokenHash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    private static void requireMethod(HttpExchange exchange, String method) {
        if (!exchange.getRequestMethod().equals(method)) {
            exchange.getResponseHeaders().set("Allow", method);
            throw new ApiError(405, "Method not allowed");
        }
    }

    private static void send(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static final class ApiError extends RuntimeException {
        private final int status;

        private ApiError(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
