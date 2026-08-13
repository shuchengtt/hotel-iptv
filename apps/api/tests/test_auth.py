from datetime import UTC, datetime
from uuid import uuid4

import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select

from iptv_api.main import app
from iptv_api.models import Admin, AuditLog
from iptv_api.security import (
    SESSION_MAX_AGE_SECONDS,
    create_session_token,
    read_session_token,
)


@pytest.fixture
async def client(db_session):
    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    from argon2 import PasswordHasher

    admin.password_hash = PasswordHasher().hash("correct-password")
    admin.failed_login_count = 0
    admin.locked_until = None
    await db_session.execute(delete(AuditLog))
    await db_session.commit()

    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as test_client:
        yield test_client

    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    admin.failed_login_count = 0
    admin.locked_until = None
    await db_session.commit()


@pytest.mark.asyncio
async def test_login_sets_http_only_cookie_and_returns_csrf_token(client) -> None:
    response = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "correct-password"},
    )

    assert response.status_code == 200
    assert response.json()["username"] == "admin"
    assert response.json()["csrf_token"]
    assert "HttpOnly" in response.headers["set-cookie"]
    assert "SameSite=lax" in response.headers["set-cookie"]

    session = await client.get("/api/v1/admin/auth/session")
    assert session.status_code == 200
    assert session.json()["csrf_token"] == response.json()["csrf_token"]


def test_signed_session_rejects_server_side_expiration() -> None:
    token, _ = create_session_token(
        uuid4(), "password-hash", now_timestamp=1_000
    )

    assert (
        read_session_token(
            token, now_timestamp=1_000 + SESSION_MAX_AGE_SECONDS + 1
        )
        is None
    )


@pytest.mark.asyncio
async def test_fifth_failed_login_locks_account_and_records_failures(
    client, db_session
) -> None:
    for _ in range(5):
        response = await client.post(
            "/api/v1/admin/auth/login",
            json={"username": "admin", "password": "wrong-password"},
        )
    assert response.status_code == 401

    locked = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "correct-password"},
    )
    assert locked.status_code == 423

    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    await db_session.refresh(admin)
    assert admin.locked_until is not None
    assert admin.locked_until > datetime.now(UTC)
    actions = (
        await db_session.scalars(
            select(AuditLog.action).order_by(AuditLog.created_at)
        )
    ).all()
    assert actions == ["admin.login.failure"] * 5 + ["admin.login.locked"]


@pytest.mark.asyncio
async def test_mutating_request_requires_matching_csrf_token(client) -> None:
    login = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "correct-password"},
    )
    assert login.status_code == 200

    missing = await client.patch(
        "/api/v1/admin/draft/hotel", json={"welcome_message": "new message"}
    )
    mismatch = await client.patch(
        "/api/v1/admin/draft/hotel",
        headers={"X-CSRF-Token": "wrong-token"},
        json={"welcome_message": "new message"},
    )

    assert missing.status_code == 403
    assert mismatch.status_code == 403


@pytest.mark.asyncio
async def test_password_change_invalidates_existing_session_and_is_audited(
    client, db_session
) -> None:
    login = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "correct-password"},
    )
    csrf = login.json()["csrf_token"]

    changed = await client.post(
        "/api/v1/admin/auth/password",
        headers={"X-CSRF-Token": csrf},
        json={
            "current_password": "correct-password",
            "new_password": "new-secure-password",
        },
    )

    assert changed.status_code == 204
    expired_session = await client.get("/api/v1/admin/auth/session")
    assert expired_session.status_code == 401
    actions = (
        await db_session.scalars(select(AuditLog.action).order_by(AuditLog.created_at))
    ).all()
    assert actions == ["admin.login.success", "admin.password.changed"]

    relogin = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "new-secure-password"},
    )
    assert relogin.status_code == 200


@pytest.mark.asyncio
async def test_logout_requires_csrf_and_clears_session(client) -> None:
    login = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "correct-password"},
    )
    csrf = login.json()["csrf_token"]

    missing_csrf = await client.post("/api/v1/admin/auth/logout")
    assert missing_csrf.status_code == 403
    logged_out = await client.post(
        "/api/v1/admin/auth/logout", headers={"X-CSRF-Token": csrf}
    )

    assert logged_out.status_code == 204
    expired_session = await client.get("/api/v1/admin/auth/session")
    assert expired_session.status_code == 401
