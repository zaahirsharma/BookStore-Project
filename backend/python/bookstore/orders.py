import json
import re
import uuid

from flask import g, request, send_file
import pymysql
import requests

from .http import ApiError, create_app, json_object, require_user
from .validation import UUID4, checkout_items, pagination

KEY = re.compile(r"[A-Za-z0-9._-]{1,128}")


def order_summary(row):
    return {
        **row,
        "created_at": row["created_at"].isoformat(timespec="microseconds") + "Z",
        "bill_url": f"/api/orders/{row['id']}/bill",
    }


class OrderStore:
    def __init__(self, config):
        self.config = config

    def connect(self):
        return pymysql.connect(
            **self.config,
            autocommit=True,
            connect_timeout=3,
            read_timeout=10,
            write_timeout=5,
            charset="utf8mb4",
            cursorclass=pymysql.cursors.DictCursor,
            init_command="SET time_zone = '+00:00', innodb_lock_wait_timeout = 5",
        )

    def ping(self):
        with self.connect() as connection, connection.cursor() as cursor:
            cursor.execute("SELECT id FROM orders LIMIT 1")

    def get_or_create_checkout(self, customer_id, key, items):
        with self.connect() as connection, connection.cursor() as cursor:
            cursor.execute(
                """
                INSERT INTO checkouts (id, user_id, request_key, request_items)
                VALUES (%s, %s, %s, %s)
                ON DUPLICATE KEY UPDATE id = id
                """,
                (str(uuid.uuid4()), customer_id, key, json.dumps(items)),
            )
            cursor.execute(
                "SELECT id, request_items FROM checkouts WHERE user_id = %s AND request_key = %s",
                (customer_id, key),
            )
            checkout = cursor.fetchone()
        if json.loads(checkout["request_items"]) != items:
            raise ApiError(409, "Idempotency-Key already belongs to a different selection")
        return checkout["id"]

    def complete_checkout(self, order_id, inventory, bills):
        # The row lock serializes retries and recovery for this checkout across processes.
        with self.connect() as connection, connection.cursor() as cursor:
            connection.begin()
            try:
                cursor.execute(
                    """
                    SELECT user_id, request_items, state, rejection
                    FROM checkouts WHERE id = %s FOR UPDATE
                    """,
                    (order_id,),
                )
                checkout = cursor.fetchone()
                if checkout["state"] == "REJECTED":
                    return {"error": checkout["rejection"]}, 409
                if checkout["state"] == "COMPLETE":
                    return {"order": self.read_order(cursor, order_id)}, 200

                result = inventory.reserve(order_id, json.loads(checkout["request_items"]))
                if "error" in result:
                    cursor.execute(
                        "UPDATE checkouts SET state = 'REJECTED', rejection = %s WHERE id = %s",
                        (result["error"], order_id),
                    )
                    connection.commit()
                    return result, 409

                items = result["items"]
                total = sum(item["quantity"] * item["unit_price_cents"] for item in items)
                cursor.execute(
                    "INSERT INTO orders (id, customer_id, total_cents) VALUES (%s, %s, %s)",
                    (order_id, checkout["user_id"], total),
                )
                cursor.executemany(
                    """
                    INSERT INTO order_items (order_id, book_id, mode, title, quantity, unit_price_cents)
                    VALUES (%s, %s, %s, %s, %s, %s)
                    """,
                    [
                        (order_id, item["book_id"], item["mode"], item["title"],
                         item["quantity"], item["unit_price_cents"])
                        for item in items
                    ],
                )
                order = self.read_order(cursor, order_id)
                # The file is written under the stable order ID. It only becomes
                # accessible from the API when the SQL transaction commits.
                bills.save(order)
                cursor.execute("UPDATE checkouts SET state = 'COMPLETE' WHERE id = %s", (order_id,))
                connection.commit()
                return {"order": order}, 201
            except Exception:
                connection.rollback()
                raise

    @staticmethod
    def read_order(cursor, order_id):
        cursor.execute(
            "SELECT id, customer_id, payment_status, total_cents, created_at FROM orders WHERE id = %s",
            (order_id,),
        )
        row = cursor.fetchone()
        if row is None:
            return None
        cursor.execute(
            """
            SELECT book_id, mode, title, quantity, unit_price_cents
            FROM order_items WHERE order_id = %s ORDER BY book_id, mode
            """,
            (order_id,),
        )
        return {**order_summary(row), "items": cursor.fetchall()}

    def get_order(self, order_id):
        with self.connect() as connection, connection.cursor() as cursor:
            return self.read_order(cursor, order_id)

    def list_orders(self, limit, offset):
        with self.connect() as connection, connection.cursor() as cursor:
            cursor.execute(
                """
                SELECT id, customer_id, payment_status, total_cents, created_at
                FROM orders ORDER BY created_at DESC, id DESC LIMIT %s OFFSET %s
                """,
                (limit, offset),
            )
            return [order_summary(row) for row in cursor.fetchall()]

    def update_payment(self, order_id, status):
        with self.connect() as connection, connection.cursor() as cursor:
            connection.begin()
            cursor.execute("UPDATE orders SET payment_status = %s WHERE id = %s", (status, order_id))
            order = self.read_order(cursor, order_id)
            connection.commit()
            return order

    def pending_checkouts(self, after):
        with self.connect() as connection, connection.cursor() as cursor:
            cursor.execute(
                """
                SELECT id FROM checkouts WHERE state = 'OPEN' AND id > %s
                    AND created_at <= CURRENT_TIMESTAMP(6) - INTERVAL 10 SECOND
                ORDER BY id LIMIT 25
                """,
                (after,),
            )
            return [row["id"] for row in cursor.fetchall()]


class Inventory:
    def __init__(self, url, token):
        self.url = url
        self.token = token

    def reserve(self, order_id, items):
        try:
            response = requests.post(
                f"{self.url}/internal/reservations/{order_id}",
                headers={"X-Internal-Token": self.token},
                json={"items": items},
                timeout=(1, 5),
            )
            if response.status_code == 409:
                return {"error": response.json()["error"]}
            response.raise_for_status()
            return {"items": response.json()["items"]}
        except (requests.RequestException, ValueError, KeyError) as error:
            raise ApiError(503, "Checkout is pending. Retry with the same Idempotency-Key") from error


def create_orders_app(store, inventory, bills, auth_url):
    app = create_app("orders")

    @app.errorhandler(pymysql.MySQLError)
    @app.errorhandler(OSError)
    def storage_error(error):
        app.logger.error("Order storage error: %s", type(error).__name__)
        return {"error": "Order storage temporarily unavailable. Retry checkout with the same Idempotency-Key"}, 503

    def require_order_id(order_id):
        if not UUID4.fullmatch(order_id):
            raise ApiError(404, "Order not found")

    def visible_order(order_id):
        require_order_id(order_id)
        order = store.get_order(order_id)
        if order is None or (g.user["role"] == "CUSTOMER" and g.user["id"] != order["customer_id"]):
            raise ApiError(404, "Order not found")
        return order

    @app.get("/health")
    def health():
        store.ping()
        return {"status": "ok"}

    @app.post("/api/orders")
    @require_user(auth_url, "CUSTOMER")
    def create_order():
        key = request.headers.get("Idempotency-Key", "")
        if not KEY.fullmatch(key):
            raise ApiError(400, "Supply a valid Idempotency-Key for this checkout")
        items = checkout_items(json_object())
        order_id = store.get_or_create_checkout(g.user["id"], key, items)
        return store.complete_checkout(order_id, inventory, bills)

    @app.get("/api/orders")
    @require_user(auth_url, "MANAGER")
    def list_orders():
        limit, offset = pagination(request.args.get("limit", "50"), request.args.get("offset", "0"))
        results = store.list_orders(limit + 1, offset)
        return {"orders": results[:limit], "next_offset": offset + limit if len(results) > limit else None}

    @app.get("/api/orders/<order_id>")
    @require_user(auth_url, "CUSTOMER", "MANAGER")
    def get_order(order_id):
        return {"order": visible_order(order_id)}

    @app.patch("/api/orders/<order_id>/payment")
    @require_user(auth_url, "MANAGER")
    def update_payment(order_id):
        require_order_id(order_id)
        body = json_object()
        if body.keys() != {"payment_status"} or body["payment_status"] not in ("PENDING", "PAID"):
            raise ApiError(400, "Payment status must be PENDING or PAID")
        order = store.update_payment(order_id, body["payment_status"])
        if order is None:
            raise ApiError(404, "Order not found")
        return {"order": order}

    @app.get("/api/orders/<order_id>/bill")
    @require_user(auth_url, "CUSTOMER", "MANAGER")
    def get_bill(order_id):
        order = visible_order(order_id)
        path = bills.path_for(order_id)
        if not path.is_file():
            path = bills.save(order)
        return send_file(path, mimetype="text/html", as_attachment=True, download_name=path.name)

    return app
