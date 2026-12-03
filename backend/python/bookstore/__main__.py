import logging
import os
import threading
import time

import pymysql
from waitress import serve

from .bills import BillFiles
from .books import BookCatalog, create_books_app
from .http import ApiError
from .mail import BillMailer
from .orders import Inventory, OrderStore, create_orders_app


def recover_checkouts(store, inventory, bills):
    logger = logging.getLogger("bookstore.checkout")
    after = ""
    while True:
        try:
            pending = store.pending_checkouts(after)
            for order_id in pending:
                try:
                    store.complete_checkout(order_id, inventory, bills)
                except (ApiError, pymysql.MySQLError, OSError) as error:
                    logger.warning("Checkout %s is pending (%s)", order_id, type(error).__name__)
            after = pending[-1] if pending else ""
        except pymysql.MySQLError as error:
            logger.warning("Checkout recovery could not read MySQL (%s)", type(error).__name__)
        time.sleep(5)


def send_bill_emails(store, mailer):
    logger = logging.getLogger("bookstore.mail")
    while True:
        try:
            for _ in range(10):
                if not store.deliver_pending_bill(mailer):
                    break
        except pymysql.MySQLError as error:
            logger.warning("Could not update the bill email queue (%s)", type(error).__name__)
        time.sleep(2)


def main():
    logging.basicConfig(level=logging.INFO)
    auth_url = os.environ["AUTH_URL"]
    internal_token = os.environ["INTERNAL_TOKEN"]
    service = os.environ["BOOKSTORE_SERVICE"]

    if service == "books":
        catalog = BookCatalog(os.environ["MONGO_URI"])
        catalog.seed()
        app = create_books_app(catalog, auth_url, internal_token)
    elif service == "orders":
        store = OrderStore({
            "host": os.environ["MYSQL_HOST"],
            "port": int(os.environ.get("MYSQL_PORT", "3306")),
            "user": os.environ["MYSQL_USER"],
            "password": os.environ["MYSQL_PASSWORD"],
            "database": "bookstore",
        })
        inventory = Inventory(os.environ["BOOKS_URL"], internal_token)
        bills = BillFiles(os.environ["BILLS_DIR"])
        app = create_orders_app(store, inventory, bills, auth_url)
        threading.Thread(target=recover_checkouts, args=(store, inventory, bills), daemon=True).start()
        if os.environ.get("SMTP_HOST"):
            threading.Thread(target=send_bill_emails, args=(store, BillMailer(bills, os.environ)),
                             daemon=True).start()
    else:
        raise ValueError(f"Unknown backend service: {service}")

    serve(app, host="0.0.0.0", port=int(os.environ.get("PORT", "8080")), threads=8)


if __name__ == "__main__":
    main()
