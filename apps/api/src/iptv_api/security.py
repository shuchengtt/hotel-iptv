import base64
import hashlib
import hmac
import json
import secrets
import time
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit
from uuid import UUID

from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError
from cryptography.fernet import Fernet, InvalidToken

from iptv_api.config import Settings


SESSION_COOKIE_NAME = "iptv_admin_session"
CSRF_HEADER_NAME = "X-CSRF-Token"
SESSION_MAX_AGE_SECONDS = 8 * 60 * 60
MASK = "********"

_settings = Settings()
_password_hasher = PasswordHasher()
_source_cipher = Fernet(_settings.source_encryption_key.encode("ascii"))


def hash_password(password: str) -> str:
    return _password_hasher.hash(password)


def verify_password(password: str, password_hash: str) -> bool:
    try:
        return _password_hasher.verify(password_hash, password)
    except (InvalidHashError, VerificationError):
        return False


def encrypt_source_secret(value: str) -> str:
    return _source_cipher.encrypt(value.encode("utf-8")).decode("ascii")


def decrypt_source_secret(value: str) -> str:
    try:
        return _source_cipher.decrypt(value.encode("ascii")).decode("utf-8")
    except (InvalidToken, UnicodeError, ValueError) as exc:
        raise ValueError("无法解密直播源凭据") from exc


def create_session_token(
    admin_id: UUID,
    password_hash: str,
    *,
    now_timestamp: int | None = None,
) -> tuple[str, str]:
    issued_at = int(time.time()) if now_timestamp is None else now_timestamp
    csrf_token = secrets.token_urlsafe(32)
    payload = {
        "admin_id": str(admin_id),
        "csrf_token": csrf_token,
        "expires_at": issued_at + SESSION_MAX_AGE_SECONDS,
        "password_version": _password_version(password_hash),
    }
    encoded = _urlsafe_encode(
        json.dumps(payload, separators=(",", ":"), sort_keys=True).encode("utf-8")
    )
    signature = _sign(encoded)
    return f"{encoded}.{signature}", csrf_token


def read_session_token(
    token: str, *, now_timestamp: int | None = None
) -> dict[str, Any] | None:
    try:
        encoded, signature = token.split(".", maxsplit=1)
        if not hmac.compare_digest(signature, _sign(encoded)):
            return None
        payload = json.loads(_urlsafe_decode(encoded))
        UUID(payload["admin_id"])
        if not all(
            isinstance(payload.get(key), str)
            for key in ("csrf_token", "password_version")
        ):
            return None
        if not isinstance(payload.get("expires_at"), int):
            return None
        now = int(time.time()) if now_timestamp is None else now_timestamp
        if now >= payload["expires_at"]:
            return None
        return payload
    except (KeyError, TypeError, ValueError, json.JSONDecodeError):
        return None


def session_matches_password(payload: dict[str, Any], password_hash: str) -> bool:
    return hmac.compare_digest(
        payload["password_version"], _password_version(password_hash)
    )


def hash_session_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def mask_source_url(value: str) -> str:
    if not value:
        return value
    try:
        parsed = urlsplit(value)
        hostname = parsed.hostname or ""
        if ":" in hostname and not hostname.startswith("["):
            hostname = f"[{hostname}]"
        if parsed.port is not None:
            hostname = f"{hostname}:{parsed.port}"
        netloc = hostname
        if parsed.username is not None or parsed.password is not None:
            netloc = f"{MASK}@{hostname}"
        query = urlencode([(key, MASK) for key, _ in parse_qsl(parsed.query)])
        return urlunsplit((parsed.scheme, netloc, parsed.path, query, parsed.fragment))
    except ValueError:
        return ""


def _password_version(password_hash: str) -> str:
    return hashlib.sha256(password_hash.encode("utf-8")).hexdigest()


def _sign(encoded_payload: str) -> str:
    digest = hmac.new(
        _settings.secret_key.encode("utf-8"),
        encoded_payload.encode("ascii"),
        hashlib.sha256,
    ).digest()
    return _urlsafe_encode(digest)


def _urlsafe_encode(value: bytes) -> str:
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")


def _urlsafe_decode(value: str) -> bytes:
    padding = "=" * (-len(value) % 4)
    return base64.urlsafe_b64decode(value + padding)
