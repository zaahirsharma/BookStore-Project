-- Use a unique, non-deliverable address for each older account with no email.
-- Existing populated addresses and IDs are preserved.
UPDATE users
SET email = CONCAT('legacy-', id, '-', UUID(), '@bookstore.invalid')
WHERE email IS NULL OR REGEXP_LIKE(email, '^[[:space:]]*$');

SET @make_email_required = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users'
            AND COLUMN_NAME = 'email' AND IS_NULLABLE = 'YES'
    ),
    'ALTER TABLE users MODIFY COLUMN email VARCHAR(254) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL',
    'SELECT 1 WHERE FALSE'
);
PREPARE make_email_required FROM @make_email_required;
EXECUTE make_email_required;
DEALLOCATE PREPARE make_email_required;

SET @prevent_blank_email = IF(
    EXISTS (
        SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users'
            AND CONSTRAINT_NAME = 'users_email_nonblank'
    ),
    'SELECT 1 WHERE FALSE',
    'ALTER TABLE users ADD CONSTRAINT users_email_nonblank CHECK (CHAR_LENGTH(TRIM(email)) > 0)'
);
PREPARE prevent_blank_email FROM @prevent_blank_email;
EXECUTE prevent_blank_email;
DEALLOCATE PREPARE prevent_blank_email;
