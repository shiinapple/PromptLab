"""Deliver one health notification independently of the application process."""
from email.message import EmailMessage
import os
import smtplib
import ssl
import sys


def send(text):
    env = os.environ
    message = EmailMessage()
    message["From"] = env["PROMPT_PRACTICE_MAIL_FROM"]
    message["To"] = env["ALERT_EMAIL_TO"]
    if len(message["To"].addresses) != 1:
        raise ValueError("Expected one recipient")
    message["Subject"] = text.splitlines()[0][:120]
    message.set_content(text)
    if not env["SPRING_MAIL_PASSWORD"]:
        raise ValueError("Missing SMTP credentials")
    with smtplib.SMTP(env["SPRING_MAIL_HOST"], int(env["SPRING_MAIL_PORT"]), timeout=10) as smtp:
        smtp.starttls(context=ssl.create_default_context())
        smtp.login(env["SPRING_MAIL_USERNAME"], env["SPRING_MAIL_PASSWORD"])
        smtp.send_message(message)


if __name__ == "__main__":
    try:
        send(sys.stdin.read())
    except (KeyError, ValueError, OSError, smtplib.SMTPException) as error:
        # SMTP response text may contain the recipient or provider details.
        sys.exit("promptlab-check: " + type(error).__name__)
