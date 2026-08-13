from datetime import UTC, datetime, timedelta

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.config import Settings
from iptv_api.dependencies import (
    AdminSession,
    get_db_session,
    require_admin_session,
    require_csrf,
)
from iptv_api.models import Admin, AdminSessionRecord
from iptv_api.security import (
    SESSION_COOKIE_NAME,
    SESSION_MAX_AGE_SECONDS,
    create_session_token,
    hash_session_token,
    hash_password,
    verify_password,
)
from iptv_api.services.audit import record_audit


router = APIRouter(prefix="/api/v1/admin/auth", tags=["admin-auth"])


class LoginRequest(BaseModel):
    username: str = Field(min_length=1, max_length=64)
    password: str = Field(min_length=1, max_length=1024)


class PasswordChangeRequest(BaseModel):
    current_password: str = Field(min_length=1, max_length=1024)
    new_password: str = Field(min_length=12, max_length=1024)


def _session_response(admin: Admin, csrf_token: str) -> dict[str, str]:
    return {
        "admin_id": str(admin.id),
        "username": admin.username,
        "csrf_token": csrf_token,
    }


def _delete_session_cookie(response: Response) -> None:
    response.delete_cookie(
        SESSION_COOKIE_NAME,
        path="/api/v1/admin",
        httponly=True,
        samesite="lax",
        secure=Settings().session_cookie_secure,
    )


@router.post("/login")
async def login(
    payload: LoginRequest,
    request: Request,
    response: Response,
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, str]:
    admin = await db.scalar(select(Admin).where(Admin.username == payload.username))
    now = datetime.now(UTC)
    client_ip = request.client.host if request.client else None

    if admin is not None and admin.locked_until is not None and admin.locked_until > now:
        record_audit(
            db,
            "admin.login.locked",
            actor_admin_id=admin.id,
            level="warning",
            details={"ip_address": client_ip},
        )
        await db.commit()
        raise HTTPException(status_code=status.HTTP_423_LOCKED, detail="管理员账户已锁定")

    password_valid = admin is not None and verify_password(
        payload.password, admin.password_hash
    )
    if not password_valid:
        if admin is not None:
            admin.failed_login_count += 1
            if admin.failed_login_count >= 5:
                admin.locked_until = now + timedelta(minutes=15)
        record_audit(
            db,
            "admin.login.failure",
            actor_admin_id=None if admin is None else admin.id,
            level="warning",
            details={"username": payload.username, "ip_address": client_ip},
        )
        await db.commit()
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED, detail="用户名或密码错误"
        )

    admin.failed_login_count = 0
    admin.locked_until = None
    record_audit(
        db,
        "admin.login.success",
        actor_admin_id=admin.id,
        details={"ip_address": client_ip},
    )
    token, csrf_token = create_session_token(admin.id, admin.password_hash)
    db.add(
        AdminSessionRecord(
            admin_id=admin.id,
            token_hash=hash_session_token(token),
            expires_at=now + timedelta(seconds=SESSION_MAX_AGE_SECONDS),
        )
    )
    await db.commit()
    response.set_cookie(
        SESSION_COOKIE_NAME,
        token,
        max_age=SESSION_MAX_AGE_SECONDS,
        httponly=True,
        samesite="lax",
        secure=Settings().session_cookie_secure,
        path="/api/v1/admin",
    )
    return _session_response(admin, csrf_token)


@router.get("/session")
async def current_session(
    admin_session: AdminSession = Depends(require_admin_session),
) -> dict[str, str]:
    return _session_response(admin_session.admin, admin_session.csrf_token)


@router.post("/logout", status_code=status.HTTP_204_NO_CONTENT)
async def logout(
    response: Response,
    admin_session: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> None:
    admin_session.record.revoked_at = datetime.now(UTC)
    await db.commit()
    _delete_session_cookie(response)


@router.post("/password", status_code=status.HTTP_204_NO_CONTENT)
async def change_password(
    payload: PasswordChangeRequest,
    response: Response,
    admin_session: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> None:
    admin = await db.get(Admin, admin_session.admin.id, with_for_update=True)
    if admin is None or not verify_password(payload.current_password, admin.password_hash):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST, detail="当前密码错误"
        )
    admin.password_hash = hash_password(payload.new_password)
    await db.execute(
        update(AdminSessionRecord)
        .where(
            AdminSessionRecord.admin_id == admin.id,
            AdminSessionRecord.revoked_at.is_(None),
        )
        .values(revoked_at=datetime.now(UTC))
    )
    record_audit(db, "admin.password.changed", actor_admin_id=admin.id)
    await db.commit()
    _delete_session_cookie(response)
