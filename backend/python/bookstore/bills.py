import html
import os
from pathlib import Path
from tempfile import NamedTemporaryFile


def money(cents):
    dollars, remainder = divmod(cents, 100)
    return f"${dollars:,}.{remainder:02d}"


def render_bill(order):
    rows = []
    for item in order["items"]:
        title = html.escape(item["title"])
        price = money(item["unit_price_cents"])
        subtotal = money(item["unit_price_cents"] * item["quantity"])
        rows.append(
            f"<tr><td>{title}</td><td>{html.escape(item['mode'])}</td>"
            f"<td>{item['quantity']}</td><td>{price}</td><td>{subtotal}</td></tr>"
        )
    order_id = html.escape(order["id"])
    total = money(order["total_cents"])

    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>BookStore bill {order_id}</title>
<style>
body {{ font: 16px system-ui, sans-serif; margin: 2rem auto; max-width: 48rem; padding: 0 1rem; }}
table {{ border-collapse: collapse; width: 100%; }}
th, td {{ text-align: left; padding: .6rem; border-bottom: 1px solid #999; }}
tfoot th {{ text-align: right; }}
</style>
</head>
<body>
<h1>BookStore bill</h1>
<p>Order ID: {order_id}</p>
<table>
<thead><tr><th>Book</th><th>Type</th><th>Quantity</th><th>Unit price</th><th>Amount</th></tr></thead>
<tbody>{''.join(rows)}</tbody>
<tfoot><tr><th colspan="4" scope="row">Total due</th><td>{total}</td></tr></tfoot>
</table>
</body>
</html>
"""


class BillFiles:
    def __init__(self, directory):
        self.directory = Path(directory).resolve()
        self.directory.mkdir(parents=True, exist_ok=True)

    def path_for(self, order_id):
        return self.directory / f"{order_id}.html"

    def save(self, order):
        final = self.path_for(order["id"])
        with NamedTemporaryFile(mode="w", encoding="utf-8", dir=self.directory, delete=False) as file:
            temporary = Path(file.name)
            try:
                file.write(render_bill(order))
                file.flush()
                os.fsync(file.fileno())
            except BaseException:
                temporary.unlink(missing_ok=True)
                raise
        try:
            temporary.replace(final)
        finally:
            temporary.unlink(missing_ok=True)
        return final
