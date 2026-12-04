from email.message import EmailMessage
import logging
import smtplib
import ssl

from .bills import render_bill, render_bill_text


class BillMailer:
    def __init__(self, bills, env):
        self.bills = bills
        self.host = env["SMTP_HOST"]
        self.port = int(env.get("SMTP_PORT", "1025"))
        self.sender = env["SMTP_FROM"]
        self.starttls = env.get("SMTP_STARTTLS", "false").lower() == "true"
        self.username = env.get("SMTP_USERNAME")
        self.password = env.get("SMTP_PASSWORD")

    def send(self, order, recipient):
        order_id = order["id"]
        try:
            message = EmailMessage()
            message["From"] = self.sender
            message["To"] = recipient
            message["Subject"] = f"BookStore bill for order {order_id}"
            message["Message-ID"] = f"<bookstore-{order_id}@bookstore.example.test>"
            message.set_content(render_bill_text(order))
            message.add_alternative(render_bill(order), subtype="html")
            message.add_attachment(self.bills.path_for(order_id).read_bytes(), maintype="text", subtype="html",
                                   filename=f"{order_id}.html")
            with smtplib.SMTP(self.host, self.port, timeout=4) as smtp:
                if self.starttls:
                    smtp.starttls(context=ssl.create_default_context())
                if self.username:
                    smtp.login(self.username, self.password or "")
                smtp.send_message(message)
            return True
        except (OSError, smtplib.SMTPException, ValueError) as error:
            logging.getLogger(__name__).warning("Bill email for order %s will retry (%s)",
                                                order_id, type(error).__name__)
            return False
