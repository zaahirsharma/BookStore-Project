package bookstore.users;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

final class UserStore {
    record Account(long id, String username, String email, String role) {}
    record Credentials(Account account, String passwordHash) {}

    private final String url;
    private final String username;
    private final String password;

    UserStore(String url, String username, String password) {
        this.url = url;
        this.username = username;
        this.password = password;
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, username, password);
    }

    void checkConnection() throws SQLException {
        // Check the table as well as connectivity so readiness includes initialization.
        try (var connection = connect();
             var statement = connection.prepareStatement("SELECT id FROM users LIMIT 1");
             var result = statement.executeQuery()) {
            result.next();
        }
    }

    Account createCustomer(String name, String email, String passwordHash) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement(
                     "INSERT INTO users (username, email, password_hash, role) VALUES (?, ?, ?, 'CUSTOMER')",
                     Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, name);
            statement.setString(2, email);
            statement.setString(3, passwordHash);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("MySQL returned no user ID");
                }
                return new Account(keys.getLong(1), name, email, "CUSTOMER");
            }
        }
    }

    void seedAccount(String name, String email, String role, String passwordHash) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement("""
                     INSERT INTO users (username, email, role, password_hash) VALUES (?, ?, ?, ?)
                     ON DUPLICATE KEY UPDATE id = id
                     """)) {
            statement.setString(1, name);
            statement.setString(2, email);
            statement.setString(3, role);
            statement.setString(4, passwordHash);
            statement.executeUpdate();
        }
    }

    Account updateEmail(Account account, String email) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement("UPDATE users SET email = ? WHERE id = ?")) {
            statement.setString(1, email);
            statement.setLong(2, account.id());
            statement.executeUpdate();
            return new Account(account.id(), account.username(), email, account.role());
        }
    }

    Credentials findCredentials(String name) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement(
                     "SELECT id, username, email, role, password_hash FROM users WHERE username = ?")) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                return result.next() ? new Credentials(account(result), result.getString("password_hash")) : null;
            }
        }
    }

    void createSession(long userId, byte[] tokenHash) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement("INSERT INTO sessions (token_hash, user_id) VALUES (?, ?)")) {
            statement.setBytes(1, tokenHash);
            statement.setLong(2, userId);
            statement.executeUpdate();
        }
    }

    Account findSession(byte[] tokenHash) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement("""
                     SELECT u.id, u.username, u.email, u.role
                     FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?
                     """)) {
            statement.setBytes(1, tokenHash);
            try (var result = statement.executeQuery()) {
                return result.next() ? account(result) : null;
            }
        }
    }

    boolean deleteSession(byte[] tokenHash) throws SQLException {
        try (var connection = connect();
             var statement = connection.prepareStatement("DELETE FROM sessions WHERE token_hash = ?")) {
            statement.setBytes(1, tokenHash);
            return statement.executeUpdate() == 1;
        }
    }

    private static Account account(ResultSet result) throws SQLException {
        return new Account(result.getLong("id"), result.getString("username"),
                result.getString("email"), result.getString("role"));
    }
}
