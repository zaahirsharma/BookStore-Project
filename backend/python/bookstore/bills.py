import html
import os
from pathlib import Path
from tempfile import NamedTemporaryFile


def money(cents):
    dollars, remainder = divmod(cents, 100)
    return f"${dollars:,}.{remainder:02d}"


def render_bill(order):
    cell = "padding:8px 6px;border-bottom:1px solid #ddd2c7;vertical-align:top"
    header = f"{cell};background:#f4eeea;color:#412831"
    headings = ("Book", "Type", "Qty", "Unit price", "Amount")
    columns = "".join(
        f'<th scope="col" align="{align}" style="{header}">{label}</th>'
        for label, align in zip(headings, ("left", "left", "right", "right", "right"))
    )
    rows = []
    for item in order["items"]:
        title = html.escape(item["title"])
        mode = html.escape(item["mode"].title())
        price = money(item["unit_price_cents"])
        subtotal = money(item["unit_price_cents"] * item["quantity"])
        rows.append(
            f'<tr><td style="{cell};overflow-wrap:anywhere">{title}</td><td style="{cell}">{mode}</td>'
            f'<td align="right" style="{cell}">{item["quantity"]}</td>'
            f'<td align="right" style="{cell};white-space:nowrap">{price}</td>'
            f'<td align="right" style="{cell};white-space:nowrap">{subtotal}</td></tr>'
        )
    order_id = html.escape(order["id"])
    total = money(order["total_cents"])

    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>BookStore bill {order_id}</title>
</head>
<body>
<div style="max-width:640px;margin:20px auto;padding:0 12px;font:14px/1.5 Arial,sans-serif;color:#30252a">
<div style="background:#382832;color:#fff;padding:16px">
<div style="font-size:14px;font-weight:bold">BookStore</div>
<h1 style="margin:2px 0 0;font-size:24px">Order bill</h1>
</div>
<p style="margin:12px 0 16px;overflow-wrap:anywhere"><strong>Order ID:</strong> {order_id}</p>
<table width="100%" style="border-collapse:collapse;font-size:14px">
<thead><tr>{columns}</tr></thead>
<tbody>{''.join(rows)}</tbody>
<tfoot><tr>
<th colspan="4" scope="row" align="right" style="{header};font-size:16px">Total due</th>
<td align="right" style="{header};font-size:16px;font-weight:bold;white-space:nowrap">{total}</td>
</tr></tfoot>
</table>
</div>
</body>
</html>
"""


def render_bill_text(order):
    lines = ["BookStore order bill", f"Order ID: {order['id']}", ""]
    for item in order["items"]:
        quantity = item["quantity"]
        unit = item["unit_price_cents"]
        lines.append(f"{item['title']} ({item['mode'].title()})")
        lines.append(f"  {quantity} × {money(unit)} = {money(quantity * unit)}")
    lines.extend(("", f"Total due: {money(order['total_cents'])}"))
    return "\n".join(lines)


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
