#!/bin/sh
set -eu

for app_password in "$USERS_DB_PASSWORD" "$ORDERS_DB_PASSWORD"; do
    case "$app_password" in
        ''|*[!0-9a-f]*) echo "Application database passwords must be lowercase hexadecimal" >&2; exit 1 ;;
    esac
done

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot bookstore <<SQL
CREATE USER 'bookstore_users'@'%' IDENTIFIED BY '$USERS_DB_PASSWORD';
CREATE USER 'bookstore_orders'@'%' IDENTIFIED BY '$ORDERS_DB_PASSWORD';
GRANT SELECT, INSERT, UPDATE ON bookstore.users TO 'bookstore_users'@'%';
GRANT SELECT, INSERT, DELETE ON bookstore.sessions TO 'bookstore_users'@'%';
GRANT SELECT, INSERT, UPDATE ON bookstore.checkouts TO 'bookstore_orders'@'%';
GRANT SELECT, INSERT, UPDATE ON bookstore.orders TO 'bookstore_orders'@'%';
GRANT SELECT, INSERT ON bookstore.order_items TO 'bookstore_orders'@'%';
SQL
