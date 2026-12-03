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
docker compose exec -T mysql sh -ec \
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot bookstore < /migrations/01-desktop-features.sql'
exec docker compose up --build --detach
