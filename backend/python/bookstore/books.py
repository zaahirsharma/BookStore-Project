from collections import Counter
from datetime import datetime, timezone
from hmac import compare_digest
import re

from bson import ObjectId
from flask import g, request
from pymongo import MongoClient, ReturnDocument, timeout
from pymongo.errors import PyMongoError
from pymongo.write_concern import WriteConcern

from .catalog_seed import DEMO_BOOKS
from .http import ApiError, create_app, json_object, require_user
from .validation import BOOK_ID, UUID4, checkout_items, pagination

COST_FIELDS = {"price_cents", "rental_price_cents"}
TEXT_FIELDS = {"title": 200, "author": 160}
BOOK_FIELDS = set(TEXT_FIELDS) | COST_FIELDS | {"available_copies"}


class BookCatalog:
    def __init__(self, uri):
        self.client = MongoClient(uri, serverSelectionTimeoutMS=4000, connectTimeoutMS=2000, timeoutMS=5000)
        db = self.client.get_default_database()
        self.books = db.books
        self.reservations = db.reservations
        self.reviews = db.reviews

    def seed(self):
        with timeout(30):
            self.books.create_index([("title", 1), ("_id", 1)], name="catalog_title")
            self.reviews.create_index([("book_id", 1), ("updated_at", -1), ("_id", 1)], name="reviews_by_book")
            for seed_id, title, author, price, rental_price, copies, rating, comment in DEMO_BOOKS:
                book_id = ObjectId(f"{seed_id:024x}")
                self.books.update_one(
                    {"_id": book_id},
                    {"$setOnInsert": {
                        "title": title, "author": author, "price_cents": price,
                        "rental_price_cents": rental_price, "available_copies": copies,
                    }},
                    upsert=True,
                )
                self.reviews.update_one(
                    {"_id": f"{book_id}:sample"},
                    {"$setOnInsert": {
                        "book_id": book_id, "user_id": None, "username": "Sample review",
                        "rating": rating, "comment": comment,
                        "updated_at": datetime(1970, 1, 1, tzinfo=timezone.utc),
                    }},
                    upsert=True,
                )

    def reserve(self, order_id, items):
        quantities = Counter()
        for item in items:
            quantities[ObjectId(item["book_id"])] += item["quantity"]

        def transact(session):
            existing = self.reservations.find_one({"_id": order_id}, session=session)
            if existing:
                if existing["request_items"] != items:
                    raise ApiError(409, "Reservation already belongs to a different selection")
                return existing["result"]

            catalog = {
                book["_id"]: book
                for book in self.books.find({"_id": {"$in": list(quantities)}}, session=session)
            }
            unavailable = next(
                (
                    book_id for book_id, count in quantities.items()
                    if book_id not in catalog or catalog[book_id]["available_copies"] < count
                ),
                None,
            )
            if unavailable is not None:
                book = catalog.get(unavailable)
                if book is None:
                    message = "A book in your cart is no longer available."
                elif book["available_copies"] == 0:
                    message = f"“{book['title']}” is out of stock."
                else:
                    message = f"“{book['title']}” has only {book['available_copies']} available."
                result = {"error": message[:255]}
            else:
                lines = []
                for item in items:
                    book = catalog[ObjectId(item["book_id"])]
                    price_field = "price_cents" if item["mode"] == "BUY" else "rental_price_cents"
                    lines.append({**item, "title": book["title"], "unit_price_cents": book[price_field]})

                for book_id, count in quantities.items():
                    self.books.update_one(
                        {"_id": book_id}, {"$inc": {"available_copies": -count}}, session=session,
                    )
                result = {"items": lines}

            self.reservations.insert_one(
                {"_id": order_id, "request_items": items, "result": result,
                 "created_at": datetime.now(timezone.utc)},
                session=session,
            )
            return result

        with timeout(4), self.client.start_session() as session:
            return session.with_transaction(transact, write_concern=WriteConcern("majority"))


def book_payload(book):
    return {"id": str(book["_id"]), **{field: book[field] for field in sorted(BOOK_FIELDS)}}


def review_payload(review):
    return {key: review[key] for key in ("user_id", "username", "rating", "comment")}


def read_book(body, *, partial=False):
    if not body or not body.keys() <= BOOK_FIELDS or (not partial and body.keys() != BOOK_FIELDS):
        raise ApiError(400, f"Book fields: {', '.join(sorted(BOOK_FIELDS))}")
    for field, value in body.items():
        if field in TEXT_FIELDS:
            if not isinstance(value, str) or not 1 <= len(value.strip()) <= TEXT_FIELDS[field]:
                raise ApiError(400, f"{field} must contain 1 to {TEXT_FIELDS[field]} characters")
            value = value.strip()
            if any(ord(character) < 32 or 0xD800 <= ord(character) <= 0xDFFF for character in value):
                raise ApiError(400, f"{field} contains an invalid character")
            body[field] = value
        else:
            minimum, maximum = (1, 100_000_000) if field in COST_FIELDS else (0, 1_000_000)
            if type(value) is not int or not minimum <= value <= maximum:
                raise ApiError(400, f"{field} must be an integer between {minimum} and {maximum}")
    return body


def create_books_app(catalog, auth_url, internal_token):
    app = create_app("books")

    @app.errorhandler(PyMongoError)
    def database_error(error):
        app.logger.error("Catalog database error: %s", type(error).__name__)
        return {"error": "Catalog database temporarily unavailable"}, 503

    @app.get("/health")
    def health():
        catalog.client.admin.command("ping")
        return {"status": "ok"}

    @app.get("/api/books")
    @require_user(auth_url, "CUSTOMER", "MANAGER")
    def search_books():
        keyword = request.args.get("q", "").strip()
        if len(keyword) > 150 or any(
            ord(character) < 32 or 0xD800 <= ord(character) <= 0xDFFF for character in keyword
        ):
            raise ApiError(400, "Search keyword must be 150 characters or fewer")
        limit, offset = pagination(request.args.get("limit", "50"), request.args.get("offset", "0"))
        query = {}
        if keyword:
            match = {"$regex": re.escape(keyword), "$options": "i"}
            query = {"$or": [{"title": match}, {"author": match}]}

        cursor = catalog.books.find(query).sort([("title", 1), ("_id", 1)]).skip(offset)
        results = [book_payload(book) for book in cursor.limit(limit + 1)]
        return {"books": results[:limit], "next_offset": offset + limit if len(results) > limit else None}

    @app.post("/api/books")
    @require_user(auth_url, "MANAGER")
    def create_book():
        book = read_book(json_object())
        book["_id"] = catalog.books.insert_one(book).inserted_id
        return {"book": book_payload(book)}, 201

    @app.patch("/api/books/<book_id>")
    @require_user(auth_url, "MANAGER")
    def update_book(book_id):
        if not BOOK_ID.fullmatch(book_id):
            raise ApiError(404, "Book not found")
        changes = read_book(json_object(), partial=True)
        book = catalog.books.find_one_and_update(
            {"_id": ObjectId(book_id)}, {"$set": changes}, return_document=ReturnDocument.AFTER,
        )
        if book is None:
            raise ApiError(404, "Book not found")
        return {"book": book_payload(book)}

    def review_book(book_id):
        if not BOOK_ID.fullmatch(book_id):
            raise ApiError(404, "Book not found")
        object_id = ObjectId(book_id)
        if catalog.books.find_one({"_id": object_id}, {"_id": 1}) is None:
            raise ApiError(404, "Book not found")
        return object_id

    @app.get("/api/books/<book_id>/reviews")
    @require_user(auth_url, "CUSTOMER", "MANAGER")
    def list_reviews(book_id):
        object_id = review_book(book_id)
        limit, offset = pagination(request.args.get("limit", "50"), request.args.get("offset", "0"))
        results = list(catalog.reviews.find({"book_id": object_id})
                       .sort([("updated_at", -1), ("_id", 1)]).skip(offset).limit(limit + 1))
        return {"reviews": [review_payload(review) for review in results[:limit]],
                "next_offset": offset + limit if len(results) > limit else None}

    @app.put("/api/books/<book_id>/reviews/me")
    @require_user(auth_url, "CUSTOMER")
    def save_review(book_id):
        object_id = review_book(book_id)
        body = json_object()
        rating = body.get("rating")
        comment = body.get("comment")
        if body.keys() != {"rating", "comment"} or type(rating) is not int or not 1 <= rating <= 5:
            raise ApiError(400, "Rating must be an integer from 1 to 5")
        if not isinstance(comment, str) or not 1 <= len(comment.strip()) <= 1000 or any(
            (ord(character) < 32 and character not in "\n\r\t") or 0xD800 <= ord(character) <= 0xDFFF
            for character in comment
        ):
            raise ApiError(400, "Enter a review of 1 to 1000 characters")
        review = {"book_id": object_id, "user_id": g.user["id"], "username": g.user["username"],
                  "rating": rating, "comment": comment.strip(), "updated_at": datetime.now(timezone.utc)}
        catalog.reviews.update_one({"_id": f"{book_id}:{g.user['id']}"}, {"$set": review}, upsert=True)
        return {"review": review_payload(review)}

    @app.post("/internal/reservations/<order_id>")
    def reserve_stock(order_id):
        token = request.headers.get("X-Internal-Token", "")
        if not compare_digest(token.encode("utf-8"), internal_token.encode("utf-8")):
            raise ApiError(403, "Service credential required")
        if not UUID4.fullmatch(order_id):
            raise ApiError(404, "Reservation not found")
        result = catalog.reserve(order_id, checkout_items(json_object()))
        return result, 409 if "error" in result else 200

    return app
