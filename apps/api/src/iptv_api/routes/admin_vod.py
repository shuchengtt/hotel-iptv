import logging
from collections.abc import Mapping
from typing import Literal
from uuid import UUID

from fastapi import APIRouter, Depends, File, Form, HTTPException, UploadFile, status
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession
from starlette.concurrency import run_in_threadpool

from iptv_api.config import Settings
from iptv_api.dependencies import (
    AdminSession,
    get_db_session,
    require_admin_session,
    require_csrf,
)
from iptv_api.models import (
    Asset,
    CurrentPublishedVersion,
    PublishedVersion,
    VodEpisode,
    VodTitle,
)
from iptv_api.services.vod_media import VodMediaError, VodStorage


logger = logging.getLogger(__name__)
router = APIRouter(prefix="/api/v1/admin/draft/vod", tags=["admin-vod"])
settings = Settings()
VodCategory = Literal["movie", "tv_series", "variety", "animation", "short_drama"]


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class VodTitleCreate(StrictModel):
    title: str = Field(min_length=1, max_length=255)
    category: VodCategory
    cover_asset_id: UUID | None = None
    introduction: str = ""
    sort_order: int = 0
    enabled: bool = False

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("节目名称不能为空")
        return value.strip()


class VodTitlePatch(StrictModel):
    title: str | None = Field(default=None, min_length=1, max_length=255)
    category: VodCategory | None = None
    cover_asset_id: UUID | None = None
    introduction: str | None = None
    sort_order: int | None = None
    enabled: bool | None = None

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str | None) -> str | None:
        if value is not None and not value.strip():
            raise ValueError("节目名称不能为空")
        return value.strip() if value is not None else None


class VodEpisodePatch(StrictModel):
    episode_number: int | None = Field(default=None, gt=0)
    name: str | None = Field(default=None, min_length=1, max_length=255)
    sort_order: int | None = None
    enabled: bool | None = None

    @field_validator("name")
    @classmethod
    def strip_name(cls, value: str | None) -> str | None:
        if value is not None and not value.strip():
            raise ValueError("分集名称不能为空")
        return value.strip() if value is not None else None


def get_vod_storage() -> VodStorage:
    return VodStorage(settings.vod_dir)


async def _require_cover(db: AsyncSession, asset_id: UUID | None) -> None:
    if asset_id is not None and await db.get(Asset, asset_id) is None:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="封面图片不存在",
        )


async def _require_title(db: AsyncSession, title_id: UUID) -> VodTitle:
    title = await db.get(VodTitle, title_id)
    if title is None:
        raise HTTPException(status_code=404, detail="点播节目不存在")
    return title


async def _require_episode(db: AsyncSession, episode_id: UUID) -> VodEpisode:
    episode = await db.get(VodEpisode, episode_id)
    if episode is None:
        raise HTTPException(status_code=404, detail="点播剧集不存在")
    return episode


async def _episodes_by_title(
    db: AsyncSession, title_ids: list[UUID]
) -> dict[UUID, list[VodEpisode]]:
    result = {title_id: [] for title_id in title_ids}
    if not title_ids:
        return result
    episodes = (
        await db.scalars(
            select(VodEpisode)
            .where(VodEpisode.title_id.in_(title_ids))
            .order_by(
                VodEpisode.sort_order,
                VodEpisode.episode_number,
                VodEpisode.created_at,
                VodEpisode.id,
            )
        )
    ).all()
    for episode in episodes:
        result.setdefault(episode.title_id, []).append(episode)
    return result


def _episode_read(episode: VodEpisode) -> dict[str, object]:
    return {
        "id": str(episode.id),
        "title_id": str(episode.title_id),
        "episode_number": episode.episode_number,
        "name": episode.name,
        "media_url": f"/vod-media/{episode.storage_key}",
        "original_filename": episode.original_filename,
        "content_type": episode.content_type,
        "size_bytes": episode.size_bytes,
        "duration_ms": episode.duration_ms,
        "width": episode.width,
        "height": episode.height,
        "video_codec": episode.video_codec,
        "audio_codec": episode.audio_codec,
        "sort_order": episode.sort_order,
        "enabled": episode.enabled,
        "created_at": episode.created_at.isoformat(),
        "updated_at": episode.updated_at.isoformat(),
    }


def _title_read(title: VodTitle, episodes: list[VodEpisode]) -> dict[str, object]:
    return {
        "id": str(title.id),
        "title": title.title,
        "category": title.category,
        "cover_asset_id": str(title.cover_asset_id) if title.cover_asset_id else None,
        "introduction": title.introduction,
        "sort_order": title.sort_order,
        "enabled": title.enabled,
        "episodes": [_episode_read(episode) for episode in episodes],
        "created_at": title.created_at.isoformat(),
        "updated_at": title.updated_at.isoformat(),
    }


async def _published_vod_ids(
    db: AsyncSession,
) -> tuple[set[UUID], set[UUID]]:
    pointer = await db.scalar(
        select(CurrentPublishedVersion).where(CurrentPublishedVersion.singleton.is_(True))
    )
    if pointer is None:
        return set(), set()
    version = await db.get(PublishedVersion, pointer.published_version_id)
    if version is None or not isinstance(version.public_payload, Mapping):
        return set(), set()
    values = version.public_payload.get("vod", [])
    if not isinstance(values, list):
        return set(), set()
    title_ids: set[UUID] = set()
    episode_ids: set[UUID] = set()
    for item in values:
        if not isinstance(item, Mapping):
            continue
        try:
            title_ids.add(UUID(str(item.get("id"))))
        except ValueError:
            pass
        episodes = item.get("episodes", [])
        if not isinstance(episodes, list):
            continue
        for episode in episodes:
            if not isinstance(episode, Mapping):
                continue
            try:
                episode_ids.add(UUID(str(episode.get("id"))))
            except ValueError:
                pass
    return title_ids, episode_ids


def _published_delete_conflict() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_409_CONFLICT,
        detail="请先停用资源并统一发布后再删除",
    )


@router.get("/titles")
async def list_titles(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> list[dict[str, object]]:
    titles = (
        await db.scalars(
            select(VodTitle).order_by(
                VodTitle.sort_order, VodTitle.created_at, VodTitle.id
            )
        )
    ).all()
    episodes = await _episodes_by_title(db, [title.id for title in titles])
    return [_title_read(title, episodes.get(title.id, [])) for title in titles]


@router.post("/titles", status_code=status.HTTP_201_CREATED)
async def create_title(
    payload: VodTitleCreate,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, object]:
    await _require_cover(db, payload.cover_asset_id)
    title = VodTitle(**payload.model_dump())
    db.add(title)
    await db.commit()
    await db.refresh(title)
    return _title_read(title, [])


@router.get("/titles/{title_id}")
async def get_title(
    title_id: UUID,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, object]:
    title = await _require_title(db, title_id)
    episodes = await _episodes_by_title(db, [title.id])
    return _title_read(title, episodes.get(title.id, []))


@router.patch("/titles/{title_id}")
async def patch_title(
    title_id: UUID,
    payload: VodTitlePatch,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, object]:
    title = await _require_title(db, title_id)
    values = payload.model_dump(exclude_unset=True)
    if "cover_asset_id" in values:
        await _require_cover(db, values["cover_asset_id"])
    for key, value in values.items():
        setattr(title, key, value)
    await db.commit()
    await db.refresh(title)
    episodes = await _episodes_by_title(db, [title.id])
    return _title_read(title, episodes.get(title.id, []))


@router.delete("/titles/{title_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_title(
    title_id: UUID,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
    storage: VodStorage = Depends(get_vod_storage),
) -> None:
    title = await _require_title(db, title_id)
    episodes = await _episodes_by_title(db, [title.id])
    published_titles, published_episodes = await _published_vod_ids(db)
    if title.id in published_titles or any(
        episode.id in published_episodes for episode in episodes.get(title.id, [])
    ):
        raise _published_delete_conflict()
    storage_keys = [episode.storage_key for episode in episodes.get(title.id, [])]
    await db.delete(title)
    await db.commit()
    for storage_key in storage_keys:
        try:
            await run_in_threadpool(storage.delete, storage_key)
        except Exception:
            logger.exception("Failed to delete unreferenced VOD file")


@router.post(
    "/titles/{title_id}/episodes", status_code=status.HTTP_201_CREATED
)
async def upload_episode(
    title_id: UUID,
    episode_number: int = Form(gt=0),
    name: str = Form(min_length=1, max_length=255),
    sort_order: int = Form(0),
    enabled: bool = Form(True),
    file: UploadFile = File(),
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
    storage: VodStorage = Depends(get_vod_storage),
) -> dict[str, object]:
    await _require_title(db, title_id)
    display_name = name.strip()
    if not display_name:
        raise HTTPException(status_code=422, detail="分集名称不能为空")
    raw_filename = file.filename or ""
    original_filename = raw_filename.replace("\\", "/").split("/")[-1]
    if not original_filename or len(original_filename) > 255:
        raise HTTPException(status_code=422, detail="视频文件名无效")
    try:
        stored = await run_in_threadpool(
            storage.store,
            file.file,
            original_filename,
            file.content_type or "",
        )
    except VodMediaError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None

    episode = VodEpisode(
        title_id=title_id,
        episode_number=episode_number,
        name=display_name,
        storage_key=stored.storage_key,
        original_filename=original_filename,
        content_type="video/mp4",
        size_bytes=stored.size_bytes,
        duration_ms=stored.info.duration_ms,
        width=stored.info.width,
        height=stored.info.height,
        video_codec=stored.info.video_codec,
        audio_codec=stored.info.audio_codec,
        sort_order=sort_order,
        enabled=enabled,
    )
    db.add(episode)
    try:
        await db.commit()
    except IntegrityError:
        await db.rollback()
        await run_in_threadpool(storage.delete, stored.storage_key)
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT, detail="同一节目中的集数不能重复"
        ) from None
    await db.refresh(episode)
    return _episode_read(episode)


@router.patch("/episodes/{episode_id}")
async def patch_episode(
    episode_id: UUID,
    payload: VodEpisodePatch,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, object]:
    episode = await _require_episode(db, episode_id)
    for key, value in payload.model_dump(exclude_unset=True).items():
        setattr(episode, key, value)
    try:
        await db.commit()
    except IntegrityError:
        await db.rollback()
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT, detail="同一节目中的集数不能重复"
        ) from None
    await db.refresh(episode)
    return _episode_read(episode)


@router.delete("/episodes/{episode_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_episode(
    episode_id: UUID,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
    storage: VodStorage = Depends(get_vod_storage),
) -> None:
    episode = await _require_episode(db, episode_id)
    _, published_episodes = await _published_vod_ids(db)
    if episode.id in published_episodes:
        raise _published_delete_conflict()
    storage_key = episode.storage_key
    await db.delete(episode)
    await db.commit()
    try:
        await run_in_threadpool(storage.delete, storage_key)
    except Exception:
        logger.exception("Failed to delete unreferenced VOD file")


@router.get("/storage")
async def storage_usage(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, int]:
    used_bytes, episode_count = (
        await db.execute(
            select(
                func.coalesce(func.sum(VodEpisode.size_bytes), 0),
                func.count(VodEpisode.id),
            )
        )
    ).one()
    return {"used_bytes": int(used_bytes), "episode_count": int(episode_count)}
