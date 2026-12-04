# BookStore Project

The CSCE 310 BookStore Project includes a Java HttpServer user API, a Flask catalog API, a Flask order and billing API, and two native JavaFX entry points for customers and managers. MySQL stores accounts and orders. MongoDB stores books, inventory, and reviews.

The [design and implementation report](docs/DESIGN.md) describes the database schema, service layers, and implementation classes. The [screen mockups](docs/screens.html) show the main desktop views. The demo checklist below maps each video segment to the assignment.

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
| FR3 (extra credit) | **Create account** requires a username, password, and valid email address. The backend validates the address and hashes the password with bcrypt. |
| FR4, FR5 | **Catalog** and **Inventory** support title and author searches and show purchase prices, rental prices, and stock. Customers can sort by price or use **In stock only**. Managers can use **Show test listings** to inspect books left behind by the test suites. |
| FR6, FR7 | Adjust buy or rent quantities with **+** or **−** in **Catalog** or **Cart**. Click a quantity to enter a number directly. Both types can be placed together in a single order. |
| FR8, FR9, FR10 (email extra credit) | Checkout automatically archives a detailed HTML bill. **Order bill** shows the unique order ID, itemized prices, total, and email status. **Open HTML bill** previews the archived file and can save a local copy. Managers can print it. The customer email displays the itemized bill and includes the archived HTML for download. |
| FR12, FR13 | Manager **Orders** lists orders and customer usernames, with a control to persist changes to payment status. |
| FR14 | Manager **Inventory** includes add and edit forms with prices and available copy counts. |
| Profiles with order history (extra credit) | Customer **Profile & orders** shows the signed-in account and its order history. |
| Book reviews and ratings (extra credit) | Select a catalog book and click **View reviews** to read reviews and add or edit your own review and rating. |
| Manager sales analytics (extra credit) | **Sales reports** shows orders within a UTC date range, paid order value, and best sellers by total copies ordered. Purchases and rentals have separate columns. |
| Modern desktop framework (extra credit) | The customer and manager JavaFX components have separate launch entry points and share the desktop sign-in window. |
| N1, N2 | The smoke test reports API timings against the 500 ms target. The JavaFX client runs network work in background virtual threads. |
| N3, N4, N5 | The Java API hashes passwords with bcrypt and supplies bearer sessions. The services check roles and customer ownership, including direct bill access. |

The app uses background requests for the three REST APIs. The default API URLs use loopback ports 8081, 8082, and 8083. Set `BOOKSTORE_USERS_URL`, `BOOKSTORE_BOOKS_URL`, or `BOOKSTORE_ORDERS_URL` to override them.

## Backend and tests

From the repository root, with Docker Desktop running and Docker Compose available:

~~~sh
./backend/start.sh
docker compose ps
python3 backend/smoke_test.py
./frontend/run.sh test
~~~

The start script generates local database passwords and an inventory service token in a Git-ignored `.env` file. It applies repeatable migrations for required email and queued delivery on new and existing databases, then starts the APIs and local mail inbox. The APIs listen on loopback. The databases are on private Compose networks. Orders, catalog changes, reviews, and bills persist across restarts in Docker volumes.

Catalog startup seeds 25 demo books with one labeled sample review per title. Existing stock, catalog edits, and customer reviews are preserved.

| Local demo role | Username | Password | Email on a fresh install |
| --- | --- | --- | --- |
| Customer | `customer` | `CustomerDemo123!` | `customer@demo.bookstore.test` |
| Manager | `admin` | `admin` | `admin@demo.bookstore.test` |

The backend seeds `admin` at startup, including on an existing database where the username is available. Public registration creates customer accounts only and reserves `admin`. Manager sign-in and the manager portal have no account creation control. Use the default credentials only for the loopback demo. Set `DEMO_CUSTOMER_PASSWORD` or `DEMO_MANAGER_PASSWORD` in `.env` before the corresponding account is first seeded to set a custom password. Export the matching variables in your terminal when running tests with custom demo credentials.

| Command | Coverage |
| --- | --- | --- |
| `python3 backend/smoke_test.py` | Live REST, required and unique emails, roles, ownership, idempotency, concurrent inventory, HTML billing, and the recipients and attachments captured by Mailpit. Use the default Mailpit SMTP setup. |
| `./frontend/run.sh test` | Live integration through the Java HTTP client and data models used by both portals. Covers signup and email updates, checkout, search, reviews, payments, and reporting. |
| `./frontend/run.sh test --offline` | Compiles the desktop and checks email formatting, cart behavior, sales calculations, and sample review responses without a backend. |
| `PYTHONPATH=backend/python python3 -m unittest discover -s backend -p 'test_*.py'` | Tests the HTML archive, HTML and plain-text email bodies, downloadable attachment, SMTP authentication, and retry behavior without Docker. |

Both live suites create uniquely named demo data and keep it available for inspection. The first test waits for API readiness.

Run `docker compose down` to stop the services and retain their data.

## Bill emails

New customer accounts require an email address at signup. Sign in with the username and password, then open **Email notifications** to update the saved address. The desktop checks email format as you type. The user API repeats the format check, trims surrounding whitespace, lowercases the address, and rejects duplicate addresses. MySQL requires an email for every user, including managers.

When upgrading, the migration preserves existing populated addresses. Older accounts with a blank or missing address get a unique `@bookstore.invalid` placeholder. These customers can sign in and use **Email notifications** to enter an address for future bills. The order service skips delivery to these migration placeholders.

Checkout always saves the HTML bill. The worker sends the itemized bill in the email body, including a plain-text version for mail apps that display text. The saved HTML is also attached. The worker retries temporary failures. An address change applies to future orders, and queued bills retain their original recipient. **Sent** indicates that SMTP accepted the message.

For the demo, use any valid test address such as `reader@example.test` and open the [local Mailpit inbox](http://127.0.0.1:8025) to see the itemized bill directly in the message. Mailpit captures the message locally. [Mailpit documentation](https://mailpit.axllent.org/docs/)

To deliver to a real inbox, configure a transactional SMTP provider such as Amazon SES or Postmark. Verify a sender with the provider, put its endpoint and SMTP credentials in the Git-ignored `.env`, then run `./backend/start.sh`. For a typical STARTTLS configuration, set `SMTP_HOST`, `SMTP_PORT=587`, `SMTP_FROM`, `SMTP_STARTTLS=true`, `SMTP_USERNAME`, and `SMTP_PASSWORD`. In an SES sandbox, use a verified recipient or request production access. [Amazon SES SMTP setup](https://docs.aws.amazon.com/ses/latest/dg/send-email-smtp.html) · [Postmark SMTP setup](https://postmarkapp.com/support/article/811-what-are-the-smtp-details-api-tokens-i-should-be-using)

## Demo and submission checklist

| Show in the video | Assignment coverage |
| --- | --- |
| Open customer and manager sign-in screens in both directions. Show that a blank or malformed signup email prevents account creation, then register with a valid email. Sign in, move between views, and show that customer credentials fail on the manager screen. | FR1, FR2, FR3, FR11 |
| Search once by title and once by author. Show title, author, price, and availability. Select books and place a single mixed purchase/rental order. | FR4–FR7 |
| Show the order ID, itemized bill, total due, and archived HTML. Open the same order from **Profile & orders**. | FR8, FR9, profile bonus |
| Show the first bill in Mailpit. Open **Email notifications**, replace the address, and place another order. Show that the new message and attachment went to the updated address. | FR10, email updates |
| Add a rating and review, then edit it and reopen the review list. | Reviews and ratings bonus |
| Log out, sign in as `admin`, open the customer's order and its print preview, and mark it paid. Add a book in **Inventory** and edit its copy count. | FR2, FR9, FR11–FR14 |
| Open **Sales reports**, choose a UTC date range containing the order, and click **Refresh report**. Show the purchase and rental counts under **Best sellers** and the paid order value above the order list. | Manager analytics bonus |
| Run both live tests on the demo machine and include the smoke test timings. Show both separate JavaFX launch entry points. | N1–N5, JavaFX bonus |

Submit the source, the design report and screen mockups, and the YouTube link or links for the recorded acceptance demo.

## Public REST API

Send Content-Type: application/json for JSON bodies and Authorization: Bearer <token> for protected endpoints. Login creates a token that stays valid until that token is logged out. Monetary values are integer USD cents. Errors use the JSON form {"error":"Message"}.

### User API at http://127.0.0.1:8081

| Method and path | Access | Request body | Success response |
| --- | --- | --- | --- |
| GET /health | Public | None | 200 with {"status":"ok"} |
| POST /api/users | Public | {"username":"reader42","password":"Example123!","email":"reader42@example.test"} | 201 with {"user":{...}} |
| PATCH /api/users/me/email | Signed-in customer | {"email":"updated-reader42@example.test"} | 200 with {"user":{...}} |
| POST /api/sessions | Public | {"username":"reader42","password":"Example123!"} | 201 with {"token":"...","user":{...}} |
| GET /api/session | Signed in | None | 200 with {"user":{...}} |
| DELETE /api/session | Signed in | None | 204 with an empty body |

A user object contains id, username, email, and role. Self-registration always creates a CUSTOMER account. Signup and email changes reject a missing, blank, or malformed email with 400. A duplicate username or email returns 409. Sign in with the username and password after registering.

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

Reviews include user_id, username, rating, and comment. Sample reviews have a null user_id and are labeled **Sample review**. Ratings are integers from 1 to 5. The signed-in customer can create or replace their one review per book.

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
