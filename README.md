# BookStore Project

Local backend for the CSCE 310 BookStore Project. It provides a Java user API, a Flask catalog API, and a Flask order and billing API for the separate customer and manager desktop clients.

## Run locally

From the repository root, with Docker Desktop running and Docker Compose available:

~~~sh
./backend/start.sh
docker compose ps
python3 backend/smoke_test.py
~~~

The start script generates local database passwords and an inventory service token in a Git-ignored .env file. It starts MySQL, a single-node MongoDB replica set, and all three APIs. The APIs listen on loopback. The databases are on private Compose networks. All demo data and generated bills persist across restarts in Docker volumes. Use the demo credentials only with this local setup.

| Seeded role | Username | Password |
| --- | --- | --- |
| Customer | customer | CustomerDemo123! |
| Manager | manager | ManagerDemo123! |

For custom demo passwords, set DEMO_CUSTOMER_PASSWORD and DEMO_MANAGER_PASSWORD in .env **before the first start**. The service seeds those accounts once. The smoke test reads those same variables from its process environment if you supply custom credentials.

To stop the backend while retaining its data:

~~~sh
docker compose down
~~~

The smoke test exercises the live REST APIs and reports representative response times. It creates uniquely named test users and books and leaves their records available for inspection.

## Public REST API

Send Content-Type: application/json for JSON bodies and Authorization: Bearer <token> for protected endpoints. Login creates a token that stays valid until that token is logged out. Monetary values are integer USD cents. Errors use the JSON form {"error":"Message"}.

### User API at http://127.0.0.1:8081

| Method and path | Access | Request body | Success response |
| --- | --- | --- | --- |
| GET /health | Public | None | 200 with {"status":"ok"} |
| POST /api/users | Public | {"username":"reader42","email":"reader42@example.test","password":"Example123!"} | 201 with {"user":{...}} |
| POST /api/sessions | Public | {"username":"reader42","password":"Example123!"} | 201 with {"token":"...","user":{...}} |
| GET /api/session | Signed in | None | 200 with {"user":{...}} |
| DELETE /api/session | Signed in | None | 204 with an empty body |

A user object contains id, username, email, and role. Self-registration always creates a CUSTOMER account. The registration endpoint checks email format and uniqueness. Sign in after registering. A duplicate username or email returns 409.

### Catalog API at http://127.0.0.1:8082

| Method and path | Access | Request body | Success response |
| --- | --- | --- | --- |
| GET /health | Public | None | 200 with {"status":"ok"} |
| GET /api/books?q=austen&limit=50&offset=0 | Customer or manager | None | 200 with {"books":[...],"next_offset":null} |
| POST /api/books | Manager | Book fields | 201 with {"book":{...}} |
| PATCH /api/books/{book_id} | Manager | One or more book fields | 200 with {"book":{...}} |

Example book fields for creation:

~~~json
{
  "title": "Pride and Prejudice",
  "author": "Jane Austen",
  "price_cents": 1299,
  "rental_price_cents": 399,
  "available_copies": 20
}
~~~

Book responses add a string id to these fields. Search matches a literal, case-insensitive substring of the title or author. An empty keyword lists the catalog. Pass next_offset to fetch subsequent results when it is present.

### Orders API at http://127.0.0.1:8083

| Method and path | Access | Request body | Success response |
| --- | --- | --- | --- |
| GET /health | Public | None | 200 with {"status":"ok"} |
| POST /api/orders | Customer | {"items":[{"book_id":"000000000000000000000001","mode":"BUY","quantity":1},{"book_id":"000000000000000000000001","mode":"RENT","quantity":1}]} | 201 for a newly completed order or 200 for a completed retry, with {"order":{...}} |
| GET /api/orders?limit=50&offset=0 | Manager | None | 200 with {"orders":[...],"next_offset":null} |
| GET /api/orders/{order_id} | Owner or manager | None | 200 with {"order":{...}} |
| PATCH /api/orders/{order_id}/payment | Manager | {"payment_status":"PAID"} | 200 with {"order":{...}} |
| GET /api/orders/{order_id}/bill | Owner or manager | None | 200 with the HTML bill as a download |

An order includes id, customer_id, payment_status, total_cents, created_at in UTC, and bill_url. Order details also include items, each with book_id, mode, title, quantity, and unit_price_cents. The list endpoint returns order summaries with next_offset for paging. A new order starts as PENDING. Managers can set either PENDING or PAID.

For checkout, send a unique Idempotency-Key header per customer and selection, such as a UUID. Reuse it when retrying the same submission after a timeout or a 503. Use a new key for a changed selection. An unavailable item or a reused key with a different selection returns 409. A rental has its own per-copy price and uses the same availability count as a purchase.

## Data and checkout

- MySQL stores users and sessions, and stores checkout requests, orders, and their line items. A user has many sessions and orders. Each order belongs to one checkout and has one or more items.
- MongoDB stores catalog books and inventory reservation results. Order items reference a MongoDB book ID and snapshot the book title and unit price at checkout.
- Checkout saves its request in MySQL, then reserves all requested copies in one MongoDB transaction. MySQL commits the order and every line item after the HTML bill is saved. The order service retries unfinished checkouts, and saved reservations let retries resume without decrementing availability twice.
