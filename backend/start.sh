#!/bin/sh
set -eu
cd "$(dirname "$0")/.."

if ! docker info >/dev/null; then
    echo "BookStore startup requires access to the Docker daemon." >&2
    exit 1
fi

if [ ! -f .env ]; then
    umask 077
    mysql_root_password=$(openssl rand -hex 32)
    users_db_password=$(openssl rand -hex 32)
    orders_db_password=$(openssl rand -hex 32)
    inventory_token=$(openssl rand -hex 32)
    (
        set -C
        printf '%s\n' \
            "MYSQL_ROOT_PASSWORD=$mysql_root_password" \
            "USERS_DB_PASSWORD=$users_db_password" \
            "ORDERS_DB_PASSWORD=$orders_db_password" \
            "BOOKSTORE_INTERNAL_TOKEN=$inventory_token" > .env
    )
fi

docker compose up --detach --wait mysql
# Pause older writers while account emails and billing eligibility change.
docker compose stop users orders
docker compose exec -T mysql sh -ec \
    'cat /migrations/01-desktop-features.sql /migrations/02-require-user-email.sql |
        MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot bookstore'
exec docker compose up --build --detach
