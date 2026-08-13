from typing import Any
from uuid import UUID

from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.models import AuditLog


def record_audit(
    session: AsyncSession,
    action: str,
    *,
    actor_admin_id: UUID | None = None,
    level: str = "info",
    details: dict[str, Any] | None = None,
) -> None:
    session.add(
        AuditLog(
            actor_admin_id=actor_admin_id,
            level=level,
            action=action,
            details=details or {},
        )
    )
