"""Exercise the BookStore REST services with uniquely named demo data."""
from concurrent.futures import ThreadPoolExecutor
from email import policy
from email.parser import BytesParser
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
MAILPIT = "http://127.0.0.1:8025"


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


def bill_messages(order_id):
    query = urlencode({"query": f'subject:"BookStore bill for order {order_id}"'})
    return expect(200, "GET", f"{MAILPIT}/api/v1/search?{query}")["messages"] or []


def assert_bill_email(order, token, recipient):
    order_url = f"{ORDERS}/api/orders/{order['id']}"
    deadline = monotonic() + 25
    while order["email_status"] != "SENT" and monotonic() < deadline:
        assert_equal(order["email_status"], "QUEUED", "Unsent bill status")
        sleep(1)
        order = expect(200, "GET", order_url, token=token)["order"]
    assert_equal(order["email_status"], "SENT", "Default local SMTP accepted the HTML bill")
    assert_equal(order["email_recipient"], recipient, "Queued bill retains its original recipient")
    messages = bill_messages(order["id"])
    assert_equal(len(messages), 1, "One matching bill arrived in Mailpit")
    with urlopen(f"{MAILPIT}/api/v1/message/{messages[0]['ID']}/raw", timeout=5) as response:
        message = BytesParser(policy=policy.default).parse(response)
    assert_equal([address.addr_spec for address in message["To"].addresses], [recipient], "SMTP recipient")
    dollars, cents = divmod(order["total_cents"], 100)
    for content_type in ("html", "plain"):
        body = message.get_body(preferencelist=(content_type,))
        if body is None:
            raise AssertionError(f"Email is missing its {content_type} bill body")
        content = body.get_content()
        assert_equal(order["id"] in content and f"${dollars:,}.{cents:02d}" in content, True,
                     f"The {content_type} bill body contains the order ID and total")
    attachments = list(message.iter_attachments())
    assert_equal(len(attachments), 1, "Bill attachment count")
    assert_equal(attachments[0].get_content_type(), "text/html", "Bill attachment media type")
    assert_equal(attachments[0].get_filename(), f"{order['id']}.html", "Bill attachment filename")
    saved_html = expect(200, "GET", f"{order_url}/bill", token=token)
    assert_equal(attachments[0].get_payload(decode=True), saved_html.encode(), "Email includes the saved HTML bill")


def main():
    ready()
    run_id = uuid4().hex[:10]
    trials = {}

    def measure(label, fn):
        started = monotonic()
        result = fn()
        trials[label] = (monotonic() - started) * 1000
        return result

    demo_manager = login("admin", os.environ.get("DEMO_MANAGER_PASSWORD", "admin"))
    demo_customer = login("customer", os.environ.get("DEMO_CUSTOMER_PASSWORD", "CustomerDemo123!"))
    for demo in (demo_manager, demo_customer):
        assert_equal("@" in (demo["user"]["email"] or ""), True, "Demo account has a stored email")
    manager = demo_manager["token"]
    other = demo_customer["token"]
    credentials = {"username": f"reader_{run_id}", "password": "LocalSmoke-123!"}
    address = f"reader-{run_id}@example.test"
    updated_address = f"changed-{run_id}@example.test"
    signup = {**credentials, "email": f" {address.upper()} "}
    invalid_addresses = (None, False, "", "  ", "invalid", ".a@example.test", "a..b@example.test",
                         "a@-example.test", "a@example-.test", "a@example", "a@exam_ple.test",
                         "a" * 65 + "@example.test", "a@example.test\r\n", "K@example.test",
                         "legacy@bookstore.invalid")
    expect(400, "POST", USERS + "/api/users", body=credentials)
    for invalid in invalid_addresses:
        expect(400, "POST", USERS + "/api/users", body={**signup, "email": invalid})
    expect(400, "POST", USERS + "/api/users", body={**signup, "role": "MANAGER"})
    expect(409, "POST", USERS + "/api/users", body={**signup, "username": "ADMIN"})
    registered = expect(201, "POST", USERS + "/api/users", body=signup)["user"]
    assert_equal(registered["role"], "CUSTOMER", "Registered role")
    assert_equal(registered["email"], address, "New account has canonical email")
    expect(409, "POST", USERS + "/api/users", body={**signup, "email": updated_address})
    expect(409, "POST", USERS + "/api/users", body={**signup, "username": f"duplicate_{run_id}"})
    expect(401, "POST", USERS + "/api/sessions", body={**credentials, "password": "wrong"})
    customer = measure("Login", lambda: login(**credentials))["token"]
    session = expect(200, "GET", USERS + "/api/session", token=customer)
    assert_equal(session["user"]["id"], registered["id"], "Session account")
    assert_equal(session["user"]["email"], address, "Session reads the registered email")

    email_path = USERS + "/api/users/me/email"
    expect(401, "PATCH", email_path, body={"email": address})
    expect(403, "PATCH", email_path, token=manager, body={"email": address})
    for invalid in invalid_addresses:
        expect(400, "PATCH", email_path, token=customer, body={"email": invalid})
    assert_equal(expect(200, "GET", USERS + "/api/session", token=customer)["user"]["email"], address,
                 "Invalid updates preserve the registered address")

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
    reviews = f"{book_path}/{book_id}/reviews"
    expect(401, "GET", reviews)
    expect(403, "PUT", reviews + "/me", token=manager, body={"rating": 5, "comment": "Manager review"})
    expect(400, "PUT", reviews + "/me", token=customer, body={"rating": 6, "comment": "Invalid rating"})
    expect(200, "PUT", reviews + "/me", token=customer, body={"rating": 4, "comment": "First review"})
    expect(200, "PUT", reviews + "/me", token=customer, body={"rating": 5, "comment": "Updated review"})
    displayed = expect(200, "GET", reviews, token=other)["reviews"]
    assert_equal(displayed, [{"user_id": registered["id"], "username": registered["username"],
                              "rating": 5, "comment": "Updated review"}], "Saved and edited review")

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
    assert_equal(placed["email_status"], "QUEUED", "First checkout queues a bill")
    assert_equal(placed["email_recipient"], address, "First checkout uses the registered email")
    assert_equal(search(book["author"])[0]["available_copies"], 2, "Reserved stock")

    replay = expect(200, "POST", orders, token=customer, body=cart, key=key)["order"]
    assert_equal(replay["id"], order_id, "Checkout retry ID")
    assert_equal(search(book["author"])[0]["available_copies"], 2, "Stock after retry")
    expect(409, "POST", orders, token=customer, body={"items": cart["items"][:1]}, key=key)
    unavailable_cart = {"items": [cart["items"][0], {**cart["items"][1], "quantity": 99}]}
    expect(409, "POST", orders, token=customer, body=unavailable_cart, key=str(uuid4()))
    assert_equal(search(book["author"])[0]["available_copies"], 2, "Stock after rejected checkout")

    updated = expect(200, "PATCH", email_path, token=customer,
                     body={"email": f" {updated_address.upper()} "})["user"]
    assert_equal(updated["email"], updated_address, "Saved notification email")
    expect(400, "PATCH", email_path, token=customer, body={"email": "wrong@"})
    persisted = login(**credentials)
    assert_equal(persisted["user"]["email"], updated_address, "Stored address survives a fresh login")
    expect(204, "DELETE", USERS + "/api/session", token=persisted["token"])
    second = {**credentials, "username": f"second_{run_id}"}
    second_address = f"second-{run_id}@example.test"
    expect(201, "POST", USERS + "/api/users", body={**second, "email": second_address})
    second_token = login(**second)["token"]
    expect(409, "PATCH", email_path, token=second_token, body={"email": updated_address})
    expect(204, "DELETE", USERS + "/api/session", token=second_token)
    assert_equal(expect(200, "GET", USERS + "/api/session", token=customer)["user"]["email"], updated_address,
                 "Session reflects notification settings")

    with ThreadPoolExecutor(max_workers=2) as pool:
        futures = [
            pool.submit(call, "POST", orders, token=customer, body={"items": [cart["items"][1]]},
                        key=str(uuid4()))
            for _ in range(2)
        ]
        responses = [future.result() for future in futures]
        assert_equal(sorted(status for status, _ in responses), [201, 409], "Concurrent stock check")
        emailed_order = next(body["order"] for status, body in responses if status == 201)
        assert_equal(emailed_order["email_recipient"], updated_address, "New bill uses the updated address")
    assert_equal(search(book["author"])[0]["available_copies"], 0, "Stock after concurrent orders")

    expect(403, "GET", orders, token=customer)
    expect(403, "GET", f"{orders}/mine", token=manager)
    owned = expect(200, "GET", f"{orders}/mine", token=customer)["orders"]
    assert_equal({order["customer_id"] for order in owned}, {registered["id"]}, "Order history owner")
    assert_equal(order_id in {order["id"] for order in owned}, True, "New order in customer history")
    other_history = expect(200, "GET", f"{orders}/mine", token=other)["orders"]
    assert_equal(order_id in {order["id"] for order in other_history}, False, "Order hidden from another customer")
    expect(404, "GET", f"{orders}/{order_id}", token=other)
    expect(404, "GET", f"{ORDERS}{placed['bill_url']}", token=other)
    listing = measure("Manager order list", lambda: expect(200, "GET", orders, token=manager)["orders"])
    assert_equal(any(order["id"] == order_id for order in listing), True, "Manager order visibility")
    expect(403, "PATCH", f"{orders}/{order_id}/payment", token=customer, body={"payment_status": "PAID"})
    expect(200, "PATCH", f"{orders}/{order_id}/payment", token=manager, body={"payment_status": "PAID"})
    detail = expect(200, "GET", f"{orders}/{order_id}", token=customer)["order"]
    assert_equal(detail["payment_status"], "PAID", "Updated payment status")
    assert_equal(detail["email_recipient"], address, "Earlier bill retains the signup address")

    order_date = placed["created_at"][:10]
    report_query = {"from": order_date, "through": order_date, "include_items": 1, "limit": 1, "offset": 0}
    while True:
        report = expect(200, "GET", f"{orders}?{urlencode(report_query)}", token=manager)
        match = next((order for order in report["orders"] if order["id"] == order_id), None)
        if match is not None:
            assert_equal(match["payment_status"], "PAID", "Sales report payment status")
            assert_equal(match["items"], detail["items"], "Paginated sales report line items")
            break
        if report["next_offset"] is None:
            raise AssertionError("Sales report is missing the paid order")
        report_query["offset"] = report["next_offset"]
    assert_equal(expect(200, "GET", f"{orders}?from=2000-01-01&through=2000-01-01",
                        token=manager)["orders"], [], "Sales report date range")
    expect(400, "GET", f"{orders}?from={order_date}", token=manager)

    bill = expect(200, "GET", f"{ORDERS}{placed['bill_url']}", token=manager)
    for text in (order_id, f"The &lt;Story&gt; {run_id}", "$13.99", "$3.99", "$21.97"):
        if text not in bill:
            raise AssertionError(f"Bill is missing {text!r}")
    assert_bill_email(placed, customer, address)
    assert_bill_email(emailed_order, customer, updated_address)
    expect(204, "DELETE", USERS + "/api/session", token=customer)
    expect(401, "GET", USERS + "/api/session", token=customer)
    expect(401, "GET", book_path, token=customer)
    expect(401, "GET", f"{orders}/{order_id}", token=customer)
    expect(204, "DELETE", USERS + "/api/session", token=other)
    expect(204, "DELETE", USERS + "/api/session", token=manager)
    for label, milliseconds in trials.items():
        print(f"{label}: {milliseconds:.0f} ms")
    print("BookStore smoke test passed.")


if __name__ == "__main__":
    main()
