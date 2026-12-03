import re

from .http import ApiError

BOOK_ID = re.compile(r"[0-9a-f]{24}")
UUID4 = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")


def pagination(limit, offset):
    if not (re.fullmatch(r"[0-9]{1,3}", limit) and 1 <= int(limit) <= 100
            and re.fullmatch(r"[0-9]{1,6}", offset)):
        raise ApiError(400, "Invalid limit or offset")
    return int(limit), int(offset)


def checkout_items(body):
    items = body.get("items")
    if body.keys() != {"items"} or not isinstance(items, list) or not 1 <= len(items) <= 50:
        raise ApiError(400, "An order must contain between 1 and 50 items")
    normalized = {}
    for item in items:
        if not isinstance(item, dict) or item.keys() != {"book_id", "mode", "quantity"}:
            raise ApiError(400, "Each item needs book_id, mode, and quantity")
        book_id = item["book_id"]
        mode = item["mode"]
        quantity = item["quantity"]
        if not isinstance(book_id, str) or not BOOK_ID.fullmatch(book_id):
            raise ApiError(400, "Invalid book ID")
        if mode not in ("BUY", "RENT"):
            raise ApiError(400, "Mode must be BUY or RENT")
        if type(quantity) is not int or not 1 <= quantity <= 99:
            raise ApiError(400, "Quantity must be an integer from 1 to 99")
        key = (book_id, mode)
        normalized[key] = normalized.get(key, 0) + quantity
        if normalized[key] > 99:
            raise ApiError(400, "Quantity must be at most 99 per book and mode")

    return [
        {"book_id": book_id, "mode": mode, "quantity": quantity}
        for (book_id, mode), quantity in sorted(normalized.items())
    ]
