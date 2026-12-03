SET @optional_email_migration = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users'
            AND COLUMN_NAME = 'email' AND IS_NULLABLE = 'NO'
    ),
    'ALTER TABLE users MODIFY COLUMN email VARCHAR(254) CHARACTER SET ascii COLLATE ascii_general_ci NULL DEFAULT NULL',
    'DO 0'
);
PREPARE optional_email_migration FROM @optional_email_migration;
EXECUTE optional_email_migration;
DEALLOCATE PREPARE optional_email_migration;

CREATE TABLE IF NOT EXISTS bill_emails (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    recipient VARCHAR(254) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at TIMESTAMP NULL DEFAULT NULL,
    KEY pending_mail (sent_at, next_attempt_at, order_id),
    FOREIGN KEY (order_id) REFERENCES orders(id)
);

GRANT SELECT (id, username, email) ON bookstore.users TO 'bookstore_orders'@'%';
GRANT SELECT, INSERT, UPDATE ON bookstore.bill_emails TO 'bookstore_orders'@'%';
