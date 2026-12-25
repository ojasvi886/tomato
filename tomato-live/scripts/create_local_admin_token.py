#!/usr/bin/env python3
"""Print a short-lived local admin JWT signed with tomato-live/.env's JWT_SECRET."""

import base64
import hashlib
import hmac
import json
import time
import uuid
from pathlib import Path


def b64url(value: bytes) -> str:
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")


def read_env(path: Path) -> dict[str, str]:
    values = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip().strip('"').strip("'")
    return values


def main() -> None:
    env_path = Path(__file__).resolve().parents[1] / ".env"
    secret = read_env(env_path).get("JWT_SECRET", "").encode()
    if len(secret) < 32:
        raise SystemExit("Set JWT_SECRET to at least 32 bytes in tomato-live/.env first")

    now = int(time.time())
    claims = {
        "iss": "tomato-live",
        "sub": str(uuid.uuid4()),
        "iat": now,
        "exp": now + 3600,
        "role": "ADMIN",
    }
    header = b64url(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = b64url(json.dumps(claims, separators=(",", ":")).encode())
    signing_input = f"{header}.{payload}".encode("ascii")
    signature = b64url(hmac.new(secret, signing_input, hashlib.sha256).digest())
    print(f"{header}.{payload}.{signature}")


if __name__ == "__main__":
    main()
