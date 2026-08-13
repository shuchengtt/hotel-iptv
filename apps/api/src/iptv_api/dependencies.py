import hmac
from collections.abc import AsyncIterator
from dataclasses import dataclass
from uuid import UUID

from fastapi import Cookie, Depends, Header, HTTPException, status
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from iptv_api.db import async_engine
from iptv_api.models import Admin
from iptv_api.security import (
    CSRF_HEADER_NAME,
    SESSION_COOKIE_NAME,
    read_session_token,
    session_matches_password,
)


session_factory = async_sessionmaker(async_engine, expire_on_commit=False)


@dataclass(frozen=True)
class AdminSession:
    admin: Admin
    csrf_token: str


async def get_db_session() -> AsyncIterator[AsyncSession]:
    async with session_factory() as session:
        yield session


async def require_admin_session(
    session_token: str | None = Cookie(default=None, alias=SESSION_COOKIE_NAME),
    db: AsyncSession = Depends(get_db_session),
) -> AdminSession:
    unauthorized = HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED, detail="管理员会话无效或已过期"
    )
    if session_token is None:
        raise unauthorized
    payload = read_session_token(session_token)
    if payload is None:
        raise unauthorized
    admin = await db.get(Admin, UUID(payload["admin_id"]))
    if admin is None or not session_matches_password(payload, admin.password_hash):
        raise unauthorized
    return AdminSession(admin=admin, csrf_token=payload["csrf_token"])


async def require_csrf(
    admin_session: AdminSession = Depends(require_admin_session),
    csrf_token: str | None = Header(default=None, alias=CSRF_HEADER_NAME),
) -> AdminSession:
    if csrf_token is None or not hmac.compare_digest(
        csrf_token, admin_session.csrf_token
    ):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN, detail="CSRF 令牌无效"
        )
    return admin_session
