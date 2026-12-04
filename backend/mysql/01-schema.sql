CREATE TABLE users (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(32) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL UNIQUE,
    email VARCHAR(254) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL UNIQUE,
    password_hash CHAR(60) CHARACTER SET ascii NOT NULL,
    role ENUM('CUSTOMER', 'MANAGER') NOT NULL,
    CONSTRAINT users_email_nonblank CHECK (CHAR_LENGTH(TRIM(email)) > 0)
);

CREATE TABLE sessions (
    token_hash BINARY(32) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE checkouts (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_items JSON NOT NULL,
    state ENUM('OPEN', 'COMPLETE', 'REJECTED') NOT NULL DEFAULT 'OPEN',
    rejection VARCHAR(255),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (user_id, request_key),
    KEY open_checkouts (state, created_at, id),
    FOREIGN KEY (user_id) REFERENCES users(id)
);

CREATE TABLE orders (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    total_cents BIGINT UNSIGNED NOT NULL,
    payment_status ENUM('PENDING', 'PAID') NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (id) REFERENCES checkouts(id),
    FOREIGN KEY (customer_id) REFERENCES users(id),
    KEY chronological_orders (created_at, id)
);

CREATE TABLE order_items (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    book_id CHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mode ENUM('BUY', 'RENT') NOT NULL,
    title VARCHAR(200) NOT NULL,
    quantity INT UNSIGNED NOT NULL,
    unit_price_cents INT UNSIGNED NOT NULL,
    PRIMARY KEY (order_id, book_id, mode),
    FOREIGN KEY (order_id) REFERENCES orders(id)
);
