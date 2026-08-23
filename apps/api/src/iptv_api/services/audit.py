from datetime import UTC, datetime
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


def record_recording_cleanup(
    session: AsyncSession,
    *,
    actor_admin_id: UUID,
    channel_ids: list[UUID],
    cutoff: datetime | None,
    deleted_count: int,
    skipped_active_count: int,
    reclaimed_bytes: int,
) -> None:
    record_audit(
        session,
        "recording.cleanup",
        actor_admin_id=actor_admin_id,
        details={
            "channel_ids": [str(channel_id) for channel_id in channel_ids],
            "cutoff": (
                cutoff.astimezone(UTC).isoformat().replace("+00:00", "Z")
                if cutoff is not None
                else None
            ),
            "deleted_count": deleted_count,
            "skipped_active_count": skipped_active_count,
            "reclaimed_bytes": reclaimed_bytes,
        },
    )
