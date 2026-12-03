# BookStore Project

The CSCE 310 BookStore Project includes a Java user API, a Flask catalog API, a Flask order and billing API, and a JavaFX desktop application with separate customer and manager portals.

## Run the desktop application

Start Docker Desktop, then run these commands from the repository root:

~~~sh
./backend/start.sh
./frontend/run.sh
~~~

Use JDK 25 and the JavaFX 25 SDK for your platform. The launcher defaults to `/Applications/JavaFX/javafx-sdk-25/lib`. Set `JAVAFX_LIB` if your SDK is installed elsewhere. On first launch Maven fetches Gson. For an offline build with an existing Gson 2.13.1 JAR, set `GSON_JAR` to its absolute path.

The application opens on customer sign-in. Click **Manager login** to switch to manager sign-in, and **Customer login** to switch back. You can also launch either entry point directly with `./frontend/run.sh customer` or `./frontend/run.sh manager`. The backend verifies each account's role and the application keeps the session while you move between screens.

| Assignment coverage | Where to find it |
| --- | --- |
| FR1, FR2, FR11 | Choose a sign-in page and authenticate. The corresponding portal opens. **Log out** revokes the session. |
| FR3 (extra credit) | Customer sign-in → **Create account** uses a username and password. Under the revised flow, customers can add an email after sign-in. |
| FR4, FR5 | **Catalog** in the customer portal and **Inventory** in the manager portal. Search by title or author and see both prices and available copies. |
| FR6, FR7 | Select books in **Catalog**, add them to buy or rent, then place a mixed order from **Cart**. |
| FR8, FR9, FR10 (email extra credit) | **Order bill** shows the unique order ID, itemized prices, total, and email delivery status. **Open HTML bill** previews and saves the generated file. Managers can print it. |
| FR12, FR13 | Manager **Orders** lists orders and customer usernames, with a control to persist changes to payment status. |
| FR14 | Manager **Inventory** includes add and edit forms with prices and available copy counts. |
| Profiles with order history (extra credit) | Customer **Profile & orders** shows the signed-in account and its order history. |
| Book reviews and ratings (extra credit) | Select a catalog book and click **View reviews** to read reviews and add or edit your own review and rating. |
| Manager sales analytics (extra credit) | **Sales reports** shows orders within a UTC date range, paid order value, and best-selling books by paid purchase quantity. |
| Modern desktop framework (extra credit) | The customer and manager JavaFX components have separate launch entry points and share the desktop sign-in window. |

The app uses background requests for the three REST APIs. The default API URLs use loopback ports 8081, 8082, and 8083. Set `BOOKSTORE_USERS_URL`, `BOOKSTORE_BOOKS_URL`, or `BOOKSTORE_ORDERS_URL` to override them.

## Backend and smoke test

From the repository root, with Docker Desktop running and Docker Compose available:

~~~sh
./backend/start.sh
docker compose ps
python3 backend/smoke_test.py
~~~

The start script generates local database passwords and an inventory service token in a Git-ignored `.env` file. It applies a repeatable migration for bill email delivery on new and existing databases, then starts the APIs and the local mail inbox. The APIs listen on loopback. The databases are on private Compose networks. Orders, catalog changes, reviews, and bills persist across restarts in Docker volumes.

New customer accounts have bill emails off. After signing in with a username and password, use **Email notifications** in the header to add or change an address. Save a blank address to turn off emails for future orders. The migration preserves existing email addresses.

New orders queue a copy of the HTML bill when the customer has an email address on file. The address in effect at checkout is saved with the queued bill. The default SMTP service captures those messages in the [local Mailpit inbox](http://127.0.0.1:8025). Use the default local SMTP settings for the smoke test. To use a configured SMTP relay instead, set `SMTP_HOST`, `SMTP_PORT`, `SMTP_FROM`, and, if required, `SMTP_STARTTLS=true`, `SMTP_USERNAME`, and `SMTP_PASSWORD` in `.env`. HTML bills are available for orders with or without email delivery.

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
| POST /api/users | Public | {"username":"reader42","password":"Example123!"} | 201 with {"user":{...}} |
| PATCH /api/users/me/email | Signed-in customer | {"email":"reader42@example.test"} or {"email":""} to turn off bill emails | 200 with {"user":{...}} |
| POST /api/sessions | Public | {"username":"reader42","password":"Example123!"} | 201 with {"token":"...","user":{...}} |
| GET /api/session | Signed in | None | 200 with {"user":{...}} |
| DELETE /api/session | Signed in | None | 204 with an empty body |

A user object contains id, username, email, and role. Self-registration always creates a CUSTOMER account with a null email. Sign in with the username and password after registering. The email settings endpoint checks the format and uniqueness of any supplied address. A duplicate username or email returns 409.

### Catalog API at http://127.0.0.1:8082

| Method and path | Access | Request body | Success response |
| --- | --- | --- | --- |
| GET /health | Public | None | 200 with {"status":"ok"} |
| GET /api/books?q=austen&limit=50&offset=0 | Customer or manager | None | 200 with {"books":[...],"next_offset":null} |
| POST /api/books | Manager | Book fields | 201 with {"book":{...}} |
| PATCH /api/books/{book_id} | Manager | One or more book fields | 200 with {"book":{...}} |
| GET /api/books/{book_id}/reviews | Customer or manager | None | 200 with {"reviews":[...],"next_offset":null} |
| PUT /api/books/{book_id}/reviews/me | Customer | {"rating":5,"comment":"A favorite."} | 200 with {"review":{...}} |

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

Reviews include user_id, username, rating, and comment. Ratings are integers from 1 to 5. The signed-in customer can create or replace their one review per book.

### Orders API at http://127.0.0.1:8083

| Method and path | Access | Request body | Success response |
| --- | --- | --- | --- |
| GET /health | Public | None | 200 with {"status":"ok"} |
| POST /api/orders | Customer | {"items":[{"book_id":"000000000000000000000001","mode":"BUY","quantity":1},{"book_id":"000000000000000000000001","mode":"RENT","quantity":1}]} | 201 for a newly completed order or 200 for a completed retry, with {"order":{...}} |
| GET /api/orders?limit=50&offset=0 | Manager | None | 200 with {"orders":[...],"next_offset":null} |
| GET /api/orders/mine?limit=50&offset=0 | Customer | None | 200 with the signed-in customer's {"orders":[...],"next_offset":null} |
| GET /api/orders/{order_id} | Owner or manager | None | 200 with {"order":{...}} |
| PATCH /api/orders/{order_id}/payment | Manager | {"payment_status":"PAID"} | 200 with {"order":{...}} |
| GET /api/orders/{order_id}/bill | Owner or manager | None | 200 with the HTML bill as a download |

An order includes id, customer_id, customer_username, payment_status, total_cents, created_at in UTC, and bill_url. Order details also include email_recipient, email_status, and items with book_id, mode, title, quantity, and unit_price_cents. The manager list accepts optional `from` and `through` dates in YYYY-MM-DD format, inclusive in UTC, and `include_items=1` for sales reports. Both order lists return next_offset for paging. A new order starts as PENDING. Managers can set either PENDING or PAID.

For checkout, send a unique Idempotency-Key header per customer and selection, such as a UUID. Reuse it when retrying the same submission after a timeout or a 503. Use a new key for a changed selection. An unavailable item or a reused key with a different selection returns 409. A rental has its own per-copy price and uses the same availability count as a purchase.

## Data and checkout

- MySQL stores users, sessions, checkout requests, orders, order items, and queued bill emails. Each order belongs to one checkout, has one or more items, and can have one bill email.
- MongoDB stores catalog books, inventory reservation results, and reviews. Order items reference a MongoDB book ID and snapshot the book title and unit price at checkout.
- Checkout saves its request in MySQL, then reserves all requested copies in one MongoDB transaction. MySQL commits the order and every line item after the HTML bill is saved. The order service retries unfinished checkouts, and saved reservations let retries resume without decrementing availability twice.
