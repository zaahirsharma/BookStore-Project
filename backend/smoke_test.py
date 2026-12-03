"""Exercise the BookStore REST services with uniquely named demo data."""
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPException
import json
import os
from time import monotonic, sleep
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from uuid import uuid4

USERS = "http://127.0.0.1:8081"
BOOKS = "http://127.0.0.1:8082"
ORDERS = "http://127.0.0.1:8083"


def call(method, url, *, token=None, body=None, key=None, timeout=12):
    headers = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if key:
        headers["Idempotency-Key"] = key
    if body is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps(body).encode()
    request = Request(url, method=method, headers=headers, data=body)
    try:
        response = urlopen(request, timeout=timeout)
    except HTTPError as error:
        response = error
    with response:
        data = response.read().decode("utf-8")
        if response.headers.get_content_type() == "application/json" and data:
            data = json.loads(data)
        return response.status, data


def expect(status, method, url, **kwargs):
    received, body = call(method, url, **kwargs)
    if received != status:
        raise AssertionError(f"{method} {url} returned {received}, expected {status}: {body}")
    return body


def assert_equal(actual, expected, label):
    if actual != expected:
        raise AssertionError(f"{label}: expected {expected!r}, got {actual!r}")


def ready():
    for service, base in (("users", USERS), ("books", BOOKS), ("orders", ORDERS)):
        url = base + "/health"
        deadline = monotonic() + 45
        last_failure = "no response"
        while monotonic() < deadline:
            try:
                status, _ = call("GET", url, timeout=2)
                if status == 200:
                    break
                last_failure = f"HTTP {status}"
            except (OSError, HTTPException) as error:
                last_failure = str(error)
            sleep(1)
        else:
            raise RuntimeError(
                f"{service} did not become ready at {url} ({last_failure}). "
                f"Run docker compose logs --tail=80 {service}."
            )


def login(username, password):
    return expect(201, "POST", USERS + "/api/sessions", body={
        "username": username, "password": password,
    })


def main():
    ready()
    run_id = uuid4().hex[:10]
    trials = {}

    def measure(label, fn):
        started = monotonic()
        result = fn()
        trials[label] = (monotonic() - started) * 1000
        return result

    manager = login("manager", os.environ.get("DEMO_MANAGER_PASSWORD", "ManagerDemo123!"))["token"]
    other = login("customer", os.environ.get("DEMO_CUSTOMER_PASSWORD", "CustomerDemo123!"))["token"]
    credentials = {"username": f"reader_{run_id}", "password": "LocalSmoke-123!"}
    account = {**credentials, "email": f"reader-{run_id}@example.test"}
    expect(400, "POST", USERS + "/api/users", body={**account, "email": "invalid"})
    expect(400, "POST", USERS + "/api/users", body={**account, "role": "MANAGER"})
    registered = expect(201, "POST", USERS + "/api/users", body=account)["user"]
    assert_equal(registered["role"], "CUSTOMER", "Registered role")
    expect(409, "POST", USERS + "/api/users", body=account)
    expect(401, "POST", USERS + "/api/sessions", body={**credentials, "password": "wrong"})
    customer = measure("Login", lambda: login(**credentials))["token"]
    session = expect(200, "GET", USERS + "/api/session", token=customer)
    assert_equal(session["user"]["id"], registered["id"], "Session account")

    book_path = BOOKS + "/api/books"
    book = {
        "title": f"The <Story> {run_id}", "author": f"Writer {run_id}",
        "price_cents": 1399, "rental_price_cents": 399, "available_copies": 4,
    }
    expect(401, "GET", book_path)
    expect(403, "POST", book_path, token=customer, body=book)
    saved_book = expect(201, "POST", book_path, token=manager, body=book)["book"]
    book_id = saved_book["id"]
    expect(403, "PATCH", f"{book_path}/{book_id}", token=customer, body={"available_copies": 10})
    expect(200, "PATCH", f"{book_path}/{book_id}", token=manager, body={"available_copies": 5})

    def search(query):
        url = f"{book_path}?{urlencode({'q': query})}"
        return expect(200, "GET", url, token=customer)["books"]

    found = measure("Catalog search", lambda: search(book["author"].upper()))
    assert_equal([item["id"] for item in found], [book_id], "Author search")
    assert_equal([item["id"] for item in search("<Story> " + run_id)], [book_id], "Title search")

    orders = ORDERS + "/api/orders"
    cart = {"items": [
        {"book_id": book_id, "mode": "BUY", "quantity": 1},
        {"book_id": book_id, "mode": "RENT", "quantity": 2},
    ]}
    key = str(uuid4())
    expect(403, "POST", orders, token=manager, body=cart, key=key)
    placed = measure("Mixed checkout", lambda: expect(
        201, "POST", orders, token=customer, body=cart, key=key,
    ))["order"]
    order_id = placed["id"]
    assert_equal(placed["payment_status"], "PENDING", "New payment status")
    assert_equal(placed["total_cents"], 2197, "Mixed checkout total")
    assert_equal(search(book["author"])[0]["available_copies"], 2, "Reserved stock")

    replay = expect(200, "POST", orders, token=customer, body=cart, key=key)["order"]
    assert_equal(replay["id"], order_id, "Checkout retry ID")
    assert_equal(search(book["author"])[0]["available_copies"], 2, "Stock after retry")
    expect(409, "POST", orders, token=customer, body={"items": cart["items"][:1]}, key=key)
    unavailable_cart = {"items": [cart["items"][0], {**cart["items"][1], "quantity": 99}]}
    expect(409, "POST", orders, token=customer, body=unavailable_cart, key=str(uuid4()))
    assert_equal(search(book["author"])[0]["available_copies"], 2, "Stock after rejected checkout")

    with ThreadPoolExecutor(max_workers=2) as pool:
        futures = [
            pool.submit(call, "POST", orders, token=customer, body={"items": [cart["items"][1]]},
                        key=str(uuid4()))
            for _ in range(2)
        ]
        assert_equal(sorted(future.result()[0] for future in futures), [201, 409], "Concurrent stock check")
    assert_equal(search(book["author"])[0]["available_copies"], 0, "Stock after concurrent orders")

    expect(403, "GET", orders, token=customer)
    expect(404, "GET", f"{orders}/{order_id}", token=other)
    expect(404, "GET", f"{ORDERS}{placed['bill_url']}", token=other)
    listing = measure("Manager order list", lambda: expect(200, "GET", orders, token=manager)["orders"])
    assert_equal(any(order["id"] == order_id for order in listing), True, "Manager order visibility")
    expect(403, "PATCH", f"{orders}/{order_id}/payment", token=customer, body={"payment_status": "PAID"})
    expect(200, "PATCH", f"{orders}/{order_id}/payment", token=manager, body={"payment_status": "PAID"})
    detail = expect(200, "GET", f"{orders}/{order_id}", token=customer)["order"]
    assert_equal(detail["payment_status"], "PAID", "Updated payment status")

    bill = expect(200, "GET", f"{ORDERS}{placed['bill_url']}", token=manager)
    for text in (order_id, f"The &lt;Story&gt; {run_id}", "$13.99", "$3.99", "$21.97"):
        if text not in bill:
            raise AssertionError(f"Bill is missing {text!r}")
    expect(204, "DELETE", USERS + "/api/session", token=customer)
    expect(401, "GET", USERS + "/api/session", token=customer)
    expect(401, "GET", book_path, token=customer)
    expect(401, "GET", f"{orders}/{order_id}", token=customer)
    for label, milliseconds in trials.items():
        print(f"{label}: {milliseconds:.0f} ms")
    print("BookStore smoke test passed.")


if __name__ == "__main__":
    main()
