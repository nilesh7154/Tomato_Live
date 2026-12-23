#!/usr/bin/env python3
"""Mock payment provider helper that builds and optionally dispatches HMAC-SHA256 signed webhooks."""

import argparse
import hashlib
import hmac
import json
import os
import sys
import time
import urllib.error
import urllib.request


def sign_payload(secret: str, timestamp: int, raw_body: bytes) -> str:
    signing_input = f"{timestamp}.".encode("utf-8") + raw_body
    digest = hmac.new(secret.encode("utf-8"), signing_input, hashlib.sha256).hexdigest()
    return f"t={timestamp},v1={digest}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Send a signed Tomato Live payment webhook")
    parser.add_argument("--base-url", default="http://localhost:8080", help="Backend base URL")
    parser.add_argument("--order-id", required=True, help="Target order UUID")
    parser.add_argument("--amount", required=True, type=float, help="Payment amount")
    parser.add_argument("--event-id", default=None, help="Webhook event id (default generated)")
    parser.add_argument("--event-type", default="payment.succeeded", choices=["payment.succeeded", "payment.failed"])
    parser.add_argument(
        "--secret",
        default=os.environ.get("PAYMENT_WEBHOOK_SECRET", "whsec_aiopen_r2_test"),
        help="Webhook HMAC secret",
    )
    parser.add_argument("--dry-run", action="store_true", help="Print signature and JSON without sending HTTP request")
    args = parser.parse_args()

    event_id = args.event_id or f"evt_{int(time.time() * 1000)}"
    payload = {
        "id": event_id,
        "type": args.event_type,
        "data": {
            "order_id": args.order_id,
            "amount": args.amount,
        },
    }
    raw_body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    timestamp = int(time.time())
    signature = sign_payload(args.secret, timestamp, raw_body)

    if args.dry_run:
        print(f"X-Signature: {signature}")
        print(raw_body.decode("utf-8"))
        return 0

    url = args.base_url.rstrip("/") + "/api/payments/webhook"
    req = urllib.request.Request(
        url,
        data=raw_body,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "X-Signature": signature,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            body = resp.read().decode("utf-8")
            print(f"HTTP {resp.status}: {body}")
            return 0
    except urllib.error.HTTPError as err:
        print(f"HTTP {err.code}: {err.read().decode('utf-8')}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
