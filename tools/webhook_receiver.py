"""A minimal webhook receiver for testing SMS Manager's forwarding. Standard library only; nothing leaves the PC.

Checks the HMAC signature (X-SmsManager-Timestamp / X-SmsManager-Signature, see engine/.../forward/Webhook.kt),
prints each payload, and appends it to a JSON-lines file.

Over USB (no LAN, no firewall change): the phone's 127.0.0.1:8787 is forwarded to this PC.
    adb -s <device> reverse tcp:8787 tcp:8787
    python -I tools/webhook_receiver.py --out received.jsonl
    In the app: URL http://127.0.0.1:8787/sms, "Allow local network" on, signing secret = SMS_WEBHOOK_SECRET.

The secret comes from the SMS_WEBHOOK_SECRET environment variable or the gitignored .env in the repo root.
"""

import argparse
import hashlib
import hmac
import json
import os
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_SKEW_SECONDS = 300
MAX_BODY_BYTES = 256 * 1024


def load_secret() -> str | None:
    if os.environ.get("SMS_WEBHOOK_SECRET"):
        return os.environ["SMS_WEBHOOK_SECRET"]
    env = Path(__file__).resolve().parent.parent / ".env"
    if env.is_file():
        for line in env.read_text(encoding="utf-8").splitlines():
            key, _, value = line.partition("=")
            if key.strip() == "SMS_WEBHOOK_SECRET":
                return value.strip()
    return None


def check_signature(secret: str, headers, body: bytes) -> str | None:
    """Returns why the request is rejected, or None when the signature is valid and fresh."""
    timestamp = headers.get("X-SmsManager-Timestamp", "")
    signature = headers.get("X-SmsManager-Signature", "")
    if not timestamp.isdigit() or not signature:
        return "missing signature headers"
    if abs(time.time() - int(timestamp)) > MAX_SKEW_SECONDS:
        return "timestamp too old or in the future"
    expected = "sha256=" + hmac.new(secret.encode(), timestamp.encode() + b"." + body, hashlib.sha256).hexdigest()
    if not hmac.compare_digest(expected, signature):
        return "bad signature"
    return None


def make_handler(secret: str | None, out: Path | None):
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            length = int(self.headers.get("Content-Length") or 0)
            if length > MAX_BODY_BYTES:
                return self._reply(413, "too large")
            body = self.rfile.read(length)
            if secret:
                problem = check_signature(secret, self.headers, body)
                if problem:
                    print(f"REJECTED {self.path}: {problem}", flush=True)
                    return self._reply(401, problem)
            try:
                payload = json.loads(body.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                print("REJECTED: body is not UTF-8 JSON", flush=True)
                return self._reply(400, "not json")
            verified = "signature OK" if secret else "UNSIGNED (no secret configured)"
            print(f"--- {time.strftime('%H:%M:%S')} {self.path} ({verified})", flush=True)
            print(json.dumps(payload, ensure_ascii=False, indent=2), flush=True)
            if out:
                with out.open("a", encoding="utf-8") as f:
                    f.write(json.dumps({"path": self.path, "verified": bool(secret), "payload": payload},
                                       ensure_ascii=False) + "\n")
            self._reply(200, "ok")

        def _reply(self, code: int, text: str):
            data = text.encode()
            self.send_response(code)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *args):  # the default access log is noise here
            pass

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", default="127.0.0.1", help="127.0.0.1 (default, for adb reverse) or a LAN address")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--out", type=Path, help="append each payload to this JSON-lines file")
    args = parser.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")  # Hebrew on a Windows console
    secret = load_secret()
    if not secret:
        print("WARNING: SMS_WEBHOOK_SECRET is not set; signatures are NOT checked", flush=True)
    print(f"Listening on http://{args.host}:{args.port}", flush=True)
    ThreadingHTTPServer((args.host, args.port), make_handler(secret, args.out)).serve_forever()


if __name__ == "__main__":
    main()
