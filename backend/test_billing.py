from email import policy
from email.parser import BytesParser
import smtplib
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from bookstore.bills import BillFiles
from bookstore.mail import BillMailer


class BillingTest(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(TemporaryDirectory())
        self.bills = BillFiles(directory)
        self.order_id = "7be50780-3802-4648-bd0a-94ea4506cb7a"
        self.recipient = "reader+books@example.test"
        self.order = {
            "id": self.order_id,
            "total_cents": 2197,
            "items": [
                {"title": "A <book> & a story", "quantity": 1, "mode": "BUY", "unit_price_cents": 1399},
                {"title": "A <book> & a story", "quantity": 2, "mode": "RENT", "unit_price_cents": 399},
            ],
        }
        self.env = {"SMTP_HOST": "mailpit", "SMTP_FROM": "bills@example.test"}

    def test_archive_without_email(self):
        path = self.bills.save(self.order)
        self.assertEqual(path, self.bills.path_for(self.order_id))
        html = path.read_text(encoding="utf-8")
        for item in (self.order_id, "A &lt;book&gt; &amp; a story", "$13.99", "$3.99", "$7.98", "$21.97"):
            self.assertIn(item, html)
        self.assertNotIn("A <book>", html)

    @patch("bookstore.mail.smtplib.SMTP")
    def test_sends_inline_bill_and_attachment_with_tls_and_auth(self, smtp):
        path = self.bills.save(self.order)
        env = {**self.env, "SMTP_HOST": "relay.example.test", "SMTP_PORT": "587",
               "SMTP_STARTTLS": "true", "SMTP_USERNAME": "test-user", "SMTP_PASSWORD": "test-password"}
        self.assertTrue(BillMailer(self.bills, env).send(self.order, self.recipient))
        smtp.assert_called_once_with("relay.example.test", 587, timeout=4)
        connection = smtp.return_value.__enter__.return_value
        self.assertEqual([call[0] for call in connection.method_calls], ["starttls", "login", "send_message"])
        connection.login.assert_called_once_with("test-user", "test-password")
        sent = connection.send_message.call_args.args[0]
        message = BytesParser(policy=policy.default).parsebytes(sent.as_bytes())
        self.assertEqual(message["To"].addresses[0].addr_spec, self.recipient)
        self.assertIn(self.order_id, message["Subject"])
        html_body = message.get_body(preferencelist=("html",))
        text_body = message.get_body(preferencelist=("plain",))
        self.assertIsNotNone(html_body)
        self.assertIsNotNone(text_body)
        self.assertEqual(html_body.get_content(), path.read_text(encoding="utf-8"))
        self.assertIn("A &lt;book&gt; &amp; a story", html_body.get_content())
        self.assertIn("A <book> & a story (Rent)", text_body.get_content())
        self.assertIn("2 × $3.99 = $7.98", text_body.get_content())
        self.assertIn("Total due: $21.97", text_body.get_content())
        attachment, = message.iter_attachments()
        self.assertEqual(attachment.get_content_type(), "text/html")
        self.assertEqual(attachment.get_filename(), f"{self.order_id}.html")
        self.assertEqual(attachment.get_payload(decode=True), path.read_bytes())

    @patch("bookstore.mail.smtplib.SMTP")
    def test_smtp_error_is_reported_for_retry(self, smtp):
        path = self.bills.save(self.order)
        smtp.return_value.__enter__.return_value.send_message.side_effect = smtplib.SMTPDataError(451, b"Retry")
        with self.assertLogs("bookstore.mail", level="WARNING"):
            self.assertFalse(BillMailer(self.bills, self.env).send(self.order, self.recipient))
        self.assertTrue(path.is_file())


if __name__ == "__main__":
    unittest.main()
