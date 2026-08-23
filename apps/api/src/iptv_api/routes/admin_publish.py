from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, status
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import (
    AdminSession,
    get_db_session,
    require_admin_session,
    require_csrf,
)
from iptv_api.config import Settings
from iptv_api.services.probe import SourceProbe
from iptv_api.services.publish import (
    PublishInProgress,
    PublishRejected,
    PublishService,
    get_current_published_version,
    get_publish_job,
)


router = APIRouter(prefix="/api/v1/admin/publish", tags=["admin-publish"])
settings = Settings()


@router.post("")
async def publish(
    request: Request,
    admin_session: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    service = PublishService(
        db,
        SourceProbe(),
        request.app.state.stream_manager,
        request.app.state.ws_hub,
        vod_dir=settings.vod_dir,
        recording_coordinator=getattr(
            request.app.state, "recording_coordinator", None
        ),
    )
    try:
        result = await service.publish(admin_session.admin.id)
    except PublishInProgress as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from None
    except PublishRejected as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail={"message": str(exc), "job_id": str(exc.job_id)},
        ) from None
    return result.model_dump(mode="json")


@router.get("/current")
async def current(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    version = await get_current_published_version(db)
    if version is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND, detail="暂无已发布配置"
        )
    return {
        "id": str(version.id),
        "version": version.version,
        "created_at": version.created_at.isoformat(),
        "public_payload": version.public_payload,
    }


@router.get("/jobs/{job_id}")
async def job(
    job_id: UUID,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    result = await get_publish_job(db, job_id)
    if result is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND, detail="发布任务不存在"
        )
    return result.model_dump(mode="json")
