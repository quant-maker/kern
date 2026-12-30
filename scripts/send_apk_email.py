#!/usr/bin/env python3
"""Send a versioned Kern APK through NetEase SMTP (SSL).

Environment:
  SMTP_USER   sender mailbox (xianqiu_li@163.com)
  SMTP_PASS   NetEase client authorization code, never the login password
  MAIL_TO     recipient mailbox
  SMTP_HOST   optional, default smtp.163.com
  SMTP_PORT   optional, default 465
  RELEASE_URL optional release link included in the body
"""
import os
import smtplib
import sys
from email.message import EmailMessage


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: send_apk_email.py <apk> [subject]", file=sys.stderr)
        return 2
    apk = sys.argv[1]
    subject = sys.argv[2] if len(sys.argv) > 2 else "Kern APK 已构建"
    user = os.environ.get("SMTP_USER", "").strip()
    password = os.environ.get("SMTP_PASS", "")
    recipient = os.environ.get("MAIL_TO", "").strip()
    host = os.environ.get("SMTP_HOST", "smtp.163.com").strip() or "smtp.163.com"
    try:
        port = int(os.environ.get("SMTP_PORT", "465"))
    except ValueError:
        port = 465

    missing = [name for name, value in (("SMTP_USER", user), ("SMTP_PASS", password),
                                        ("MAIL_TO", recipient)) if not value]
    if missing:
        print("missing mail secrets: " + ", ".join(missing), file=sys.stderr)
        return 2
    if not os.path.isfile(apk):
        print(f"APK not found: {apk}", file=sys.stderr)
        return 2

    filename = os.path.basename(apk)
    size = os.path.getsize(apk)
    msg = EmailMessage()
    msg["From"] = user
    msg["To"] = recipient
    msg["Subject"] = subject
    release_url = os.environ.get("RELEASE_URL", "").strip()
    body = [f"附件是 {filename}（{size / 1024 / 1024:.2f} MB）。"]
    if release_url:
        body.append(f"Release: {release_url}")
    body.append("这是Kern版本发布流程自动发送的邮件。")
    msg.set_content("\n".join(body))
    with open(apk, "rb") as f:
        msg.add_attachment(f.read(), maintype="application",
                           subtype="vnd.android.package-archive", filename=filename)

    print(f"sending {filename} ({size} bytes) via {host}:{port} to {recipient}")
    with smtplib.SMTP_SSL(host, port, timeout=120) as smtp:
        smtp.login(user, password)
        smtp.send_message(msg)
    print("email sent")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
