import ipaddress
import re
from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, File, HTTPException, UploadFile, status
from fastapi.responses import FileResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from sqlalchemy import select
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
from iptv_api.models import Asset, DraftAnnouncement, DraftChannel, DraftHotel
from iptv_api.security import MASK, encrypt_source_secret, mask_source_url
from iptv_api.services.assets import (
    delete_stored_asset,
    safe_asset_path,
    validate_and_store_image,
)
from iptv_api.services.probe import ProbeError, SourceCredentials, SourceProbe
from iptv_api.services.source_input import multicast_source_url


router = APIRouter(prefix="/api/v1/admin", tags=["admin-content"])
settings = Settings()
SLUG_PATTERN = re.compile(r"^[a-z0-9-]+$")


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class HotelPatch(StrictModel):
    name: str | None = Field(default=None, max_length=255)
    logo_asset_id: UUID | None = None
    welcome_message: str | None = Field(default=None, max_length=500)
    description: str | None = None
    phone: str | None = Field(default=None, max_length=64)
    address: str | None = Field(default=None, max_length=500)
    gallery_asset_ids: list[UUID] | None = None

    @field_validator("name", "welcome_message")
    @classmethod
    def require_non_blank(cls, value: str | None) -> str | None:
        if value is not None and not value.strip():
            raise ValueError("不能为空")
        return value.strip() if value is not None else None


class ChannelFields(StrictModel):
    number: int = Field(gt=0)
    name: str = Field(min_length=1, max_length=255)
    slug: str = Field(min_length=1, max_length=128, pattern=r"^[a-z0-9-]+$")
    logo_asset_id: UUID | None = None
    sort_order: int = 0
    enabled: bool = False
    source_type: Literal["hls", "http_stream", "rtsp"] = "hls"
    source_url: str = ""
    source_username: str | None = Field(default=None, max_length=255)
    source_password: str | None = Field(default=None, max_length=4096)
    source_headers: dict[str, str] = Field(default_factory=dict)
    source_mode: Literal["unicast", "multicast"] = "unicast"
    multicast_address: str = Field(default="", max_length=45)
    multicast_port: int | None = Field(default=None, ge=1, le=65535)

    @field_validator("name")
    @classmethod
    def strip_required_name(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("不能为空")
        return value.strip()

    @model_validator(mode="after")
    def validate_source(self):
        _validate_source(self.source_type, self.source_url, self.source_headers)
        _validate_multicast_source(
            self.source_mode, self.multicast_address, self.multicast_port
        )
        return self


class ChannelPatch(StrictModel):
    number: int | None = Field(default=None, gt=0)
    name: str | None = Field(default=None, max_length=255)
    slug: str | None = Field(default=None, max_length=128, pattern=r"^[a-z0-9-]+$")
    logo_asset_id: UUID | None = None
    sort_order: int | None = None
    enabled: bool | None = None
    source_type: Literal["hls", "http_stream", "rtsp"] | None = None
    source_url: str | None = None
    source_username: str | None = Field(default=None, max_length=255)
    source_password: str | None = Field(default=None, max_length=4096)
    source_headers: dict[str, str] | None = None
    source_mode: Literal["unicast", "multicast"] | None = None
    multicast_address: str | None = Field(default=None, max_length=45)
    multicast_port: int | None = Field(default=None, ge=1, le=65535)

    @field_validator("name")
    @classmethod
    def strip_optional_name(cls, value: str | None) -> str | None:
        if value is not None and not value.strip():
            raise ValueError("不能为空")
        return value.strip() if value is not None else None


class AnnouncementCreate(StrictModel):
    title: str = Field(min_length=1, max_length=255)
    summary: str = Field(min_length=1, max_length=500)
    content: str = Field(min_length=1)
    starts_at: datetime
    ends_at: datetime
    sort_order: int = 0
    enabled: bool = True

    @model_validator(mode="after")
    def validate_window(self):
        if self.starts_at >= self.ends_at:
            raise ValueError("公告开始时间必须早于结束时间")
        return self


class AnnouncementPatch(StrictModel):
    title: str | None = Field(default=None, min_length=1, max_length=255)
    summary: str | None = Field(default=None, min_length=1, max_length=500)
    content: str | None = Field(default=None, min_length=1)
    starts_at: datetime | None = None
    ends_at: datetime | None = None
    sort_order: int | None = None
    enabled: bool | None = None


def _validate_source(source_type: str, source_url: str, headers: dict[str, str]) -> None:
    if source_url:
        valid = {
            "hls": r"^https?://.*\.m3u8(?:[?#].*)?$",
            "http_stream": r"^https?://",
            "rtsp": r"^rtsp://",
        }
        if re.search(valid[source_type], source_url, flags=re.IGNORECASE) is None:
            raise ValueError("直播源类型与地址协议不匹配")
    if len(headers) > 64 or any(
        not key or "\r" in key or "\n" in key or "\r" in value or "\n" in value
        for key, value in headers.items()
    ):
        raise ValueError("直播源请求头无效")


def _validate_multicast_source(
    source_mode: str, multicast_address: str, multicast_port: int | None
) -> None:
    address = multicast_address.strip()
    if not address and multicast_port is None and source_mode == "unicast":
        return
    if not address:
        raise ValueError("组播地址不能为空")
    try:
        parsed = ipaddress.IPv4Address(address)
    except ipaddress.AddressValueError as exc:
        raise ValueError("组播地址必须是有效的 IPv4 地址") from exc
    if not parsed.is_multicast:
        raise ValueError("组播地址必须位于 IPv4 组播范围")
    if multicast_port is None:
        raise ValueError("组播端口不能为空")


async def _require_assets(db: AsyncSession, asset_ids: list[UUID | None]) -> None:
    required = {asset_id for asset_id in asset_ids if asset_id is not None}
    if not required:
        return
    existing = set(
        (await db.scalars(select(Asset.id).where(Asset.id.in_(required)))).all()
    )
    if existing != required:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="引用的图片资源不存在",
        )


def _hotel_read(hotel: DraftHotel) -> dict:
    return {
        "id": str(hotel.id),
        "name": hotel.name,
        "logo_asset_id": _uuid(hotel.logo_asset_id),
        "welcome_message": hotel.welcome_message,
        "description": hotel.description,
        "phone": hotel.phone,
        "address": hotel.address,
        "gallery_asset_ids": hotel.gallery_asset_ids,
    }


def _channel_read(channel: DraftChannel) -> dict:
    return {
        "id": str(channel.id),
        "number": channel.number,
        "name": channel.name,
        "slug": channel.slug,
        "logo_asset_id": _uuid(channel.logo_asset_id),
        "sort_order": channel.sort_order,
        "enabled": channel.enabled,
        "source_type": channel.source_type,
        "source_url": mask_source_url(channel.source_url),
        "source_username": channel.source_username,
        "source_password": MASK if channel.source_password_encrypted else None,
        "source_headers": {
            key: MASK for key in channel.source_headers_encrypted
        },
        "source_mode": channel.source_mode,
        "multicast_address": channel.multicast_address,
        "multicast_port": channel.multicast_port,
        "media_path": channel.media_path,
    }


def _announcement_read(item: DraftAnnouncement) -> dict:
    return {
        "id": str(item.id),
        "title": item.title,
        "summary": item.summary,
        "content": item.content,
        "starts_at": item.starts_at.isoformat(),
        "ends_at": item.ends_at.isoformat(),
        "sort_order": item.sort_order,
        "enabled": item.enabled,
    }


def _asset_read(asset: Asset) -> dict:
    return {
        "id": str(asset.id),
        "storage_key": asset.storage_key,
        "original_filename": asset.original_filename,
        "content_type": asset.content_type,
        "size_bytes": asset.size_bytes,
    }


def _uuid(value: UUID | None) -> str | None:
    return None if value is None else str(value)


def get_source_probe() -> SourceProbe:
    return SourceProbe()


async def _commit_or_conflict(db: AsyncSession) -> None:
    try:
        await db.commit()
    except IntegrityError:
        await db.rollback()
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="频道号、标识或媒体路径已存在",
        ) from None


@router.get("/draft/hotel")
async def get_hotel(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    hotel = await db.scalar(select(DraftHotel).order_by(DraftHotel.created_at).limit(1))
    if hotel is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="酒店草稿不存在")
    return _hotel_read(hotel)


@router.patch("/draft/hotel")
async def patch_hotel(
    payload: HotelPatch,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    hotel = await db.scalar(select(DraftHotel).order_by(DraftHotel.created_at).limit(1))
    if hotel is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="酒店草稿不存在")
    values = payload.model_dump(exclude_unset=True)
    gallery = values.get("gallery_asset_ids", hotel.gallery_asset_ids)
    await _require_assets(db, [values.get("logo_asset_id"), *gallery])
    for key, value in values.items():
        setattr(hotel, key, [str(item) for item in value] if key == "gallery_asset_ids" else value)
    await db.commit()
    await db.refresh(hotel)
    return _hotel_read(hotel)


@router.get("/draft/channels")
async def list_channels(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> list[dict]:
    channels = (
        await db.scalars(select(DraftChannel).order_by(DraftChannel.sort_order, DraftChannel.number))
    ).all()
    return [_channel_read(channel) for channel in channels]


@router.post("/draft/channels", status_code=status.HTTP_201_CREATED)
async def create_channel(
    payload: ChannelFields,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    await _require_assets(db, [payload.logo_asset_id])
    channel = DraftChannel(
        number=payload.number,
        name=payload.name,
        slug=payload.slug,
        logo_asset_id=payload.logo_asset_id,
        sort_order=payload.sort_order,
        enabled=payload.enabled,
        source_type=payload.source_type,
        source_url=payload.source_url,
        source_username=payload.source_username,
        source_password_encrypted=(
            encrypt_source_secret(payload.source_password) if payload.source_password else None
        ),
        source_headers_encrypted={
            key: encrypt_source_secret(value) for key, value in payload.source_headers.items()
        },
        source_mode=payload.source_mode,
        multicast_address=payload.multicast_address.strip(),
        multicast_port=payload.multicast_port,
        media_path=f"/live/{payload.slug}",
    )
    db.add(channel)
    await _commit_or_conflict(db)
    await db.refresh(channel)
    return _channel_read(channel)


@router.get("/draft/channels/{channel_id}")
async def get_channel(
    channel_id: UUID,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    channel = await db.get(DraftChannel, channel_id)
    if channel is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="频道不存在")
    return _channel_read(channel)


@router.patch("/draft/channels/{channel_id}")
async def patch_channel(
    channel_id: UUID,
    payload: ChannelPatch,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    channel = await db.get(DraftChannel, channel_id)
    if channel is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="频道不存在")
    values = payload.model_dump(exclude_unset=True)
    source_type = values.get("source_type", channel.source_type)
    source_url = values.get("source_url", channel.source_url)
    headers = values.get("source_headers")
    source_mode = values.get("source_mode", channel.source_mode)
    multicast_address = values.get("multicast_address", channel.multicast_address) or ""
    multicast_port = values.get("multicast_port", channel.multicast_port)
    try:
        _validate_source(source_type, source_url, headers or {})
        _validate_multicast_source(
            source_mode, multicast_address, multicast_port
        )
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail=str(exc),
        ) from None
    await _require_assets(db, [values.get("logo_asset_id")])

    if "source_password" in values:
        password = values.pop("source_password")
        channel.source_password_encrypted = (
            encrypt_source_secret(password) if password else None
        )
    if "source_headers" in values:
        header_values = values.pop("source_headers") or {}
        channel.source_headers_encrypted = {
            key: encrypt_source_secret(value) for key, value in header_values.items()
        }
    if "multicast_address" in values:
        values["multicast_address"] = (values["multicast_address"] or "").strip()
    if "slug" in values:
        channel.media_path = f"/live/{values['slug']}"
    for key, value in values.items():
        setattr(channel, key, value)
    await _commit_or_conflict(db)
    await db.refresh(channel)
    return _channel_read(channel)


@router.delete("/draft/channels/{channel_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_channel(
    channel_id: UUID,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> None:
    channel = await db.get(DraftChannel, channel_id)
    if channel is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="频道不存在")
    await db.delete(channel)
    try:
        await db.commit()
    except IntegrityError:
        await db.rollback()
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="频道正在被使用") from None


@router.post("/draft/channels/{channel_id}/probe")
async def probe_channel(
    channel_id: UUID,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
    source_probe: SourceProbe = Depends(get_source_probe),
) -> dict:
    channel = await db.get(DraftChannel, channel_id)
    if channel is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="频道不存在")
    if channel.source_mode == "multicast":
        if not channel.multicast_address or channel.multicast_port is None:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                detail="组播源配置不完整",
            )
        source = SourceCredentials(
            source_type="udp_multicast",
            source_url=multicast_source_url(
                channel.multicast_address, channel.multicast_port
            ),
            source_username=None,
            source_password_encrypted=None,
            source_headers_encrypted={},
        )
    else:
        source = SourceCredentials(
            source_type=channel.source_type,
            source_url=channel.source_url,
            source_username=channel.source_username,
            source_password_encrypted=channel.source_password_encrypted,
            source_headers_encrypted=channel.source_headers_encrypted,
        )
    try:
        result = await run_in_threadpool(source_probe.probe, source)
    except ProbeError as exc:
        raise HTTPException(status_code=exc.status_code, detail=exc.detail()) from None
    characteristics = result.characteristics
    return {
        "video_codec": result.video_codec,
        "audio_codec": result.audio_codec,
        "width": result.width,
        "height": result.height,
        "frame_rate": result.frame_rate,
        "bitrate_bps": result.bitrate_bps,
        "compatible": result.compatible,
        "processing_profile": result.processing_profile,
        "video_profile": characteristics.video_profile,
        "video_level": characteristics.video_level,
        "pixel_format": characteristics.pixel_format,
        "video_bitrate_bps": characteristics.video_bitrate_bps,
        "audio_sample_rate": characteristics.audio_sample_rate,
        "audio_channels": characteristics.audio_channels,
        "audio_bitrate_bps": characteristics.audio_bitrate_bps,
        "gop_seconds": characteristics.gop_seconds,
        "av_offset_ms": characteristics.av_offset_ms,
        "timestamp_discontinuities": characteristics.timestamp_discontinuities,
        "decode_errors": characteristics.decode_errors,
    }


@router.get("/draft/announcements")
async def list_announcements(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> list[dict]:
    items = (
        await db.scalars(
            select(DraftAnnouncement).order_by(
                DraftAnnouncement.sort_order, DraftAnnouncement.starts_at
            )
        )
    ).all()
    return [_announcement_read(item) for item in items]


@router.post("/draft/announcements", status_code=status.HTTP_201_CREATED)
async def create_announcement(
    payload: AnnouncementCreate,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    item = DraftAnnouncement(**payload.model_dump())
    db.add(item)
    await db.commit()
    await db.refresh(item)
    return _announcement_read(item)


@router.get("/draft/announcements/{announcement_id}")
async def get_announcement(
    announcement_id: UUID,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    item = await db.get(DraftAnnouncement, announcement_id)
    if item is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="公告不存在")
    return _announcement_read(item)


@router.patch("/draft/announcements/{announcement_id}")
async def patch_announcement(
    announcement_id: UUID,
    payload: AnnouncementPatch,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    item = await db.get(DraftAnnouncement, announcement_id)
    if item is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="公告不存在")
    values = payload.model_dump(exclude_unset=True)
    starts_at = values.get("starts_at", item.starts_at)
    ends_at = values.get("ends_at", item.ends_at)
    if starts_at >= ends_at:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="公告开始时间必须早于结束时间",
        )
    for key, value in values.items():
        setattr(item, key, value)
    await db.commit()
    await db.refresh(item)
    return _announcement_read(item)


@router.delete("/draft/announcements/{announcement_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_announcement(
    announcement_id: UUID,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> None:
    item = await db.get(DraftAnnouncement, announcement_id)
    if item is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="公告不存在")
    await db.delete(item)
    await db.commit()


@router.get("/assets")
async def list_assets(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> list[dict]:
    assets = (await db.scalars(select(Asset).order_by(Asset.created_at))).all()
    return [_asset_read(asset) for asset in assets]


@router.post("/assets", status_code=status.HTTP_201_CREATED)
async def upload_asset(
    file: Annotated[UploadFile, File()],
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    storage_key, content_type, size_bytes = await validate_and_store_image(
        file, settings.assets_dir
    )
    original_filename = (file.filename or "image").replace("\\", "/").rsplit("/", 1)[-1]
    asset = Asset(
        storage_key=storage_key,
        original_filename=original_filename[:255],
        content_type=content_type,
        size_bytes=size_bytes,
    )
    db.add(asset)
    try:
        await db.commit()
    except Exception:
        delete_stored_asset(settings.assets_dir, storage_key)
        raise
    await db.refresh(asset)
    return _asset_read(asset)


@router.get("/assets/content/{storage_key}")
async def get_asset_content(
    storage_key: str,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
):
    asset = await db.scalar(select(Asset).where(Asset.storage_key == storage_key))
    if asset is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    path = safe_asset_path(settings.assets_dir, asset.storage_key)
    if not path.is_file():
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    return FileResponse(path, media_type=asset.content_type, filename=asset.original_filename)


@router.get("/assets/{asset_id}")
async def get_asset(
    asset_id: UUID,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict:
    asset = await db.get(Asset, asset_id)
    if asset is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    return _asset_read(asset)


@router.delete("/assets/{asset_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_asset(
    asset_id: UUID,
    _: AdminSession = Depends(require_csrf),
    db: AsyncSession = Depends(get_db_session),
) -> None:
    asset = await db.get(Asset, asset_id)
    if asset is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    storage_key = asset.storage_key
    await db.delete(asset)
    try:
        await db.commit()
    except IntegrityError:
        await db.rollback()
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="资源正在被使用") from None
    delete_stored_asset(settings.assets_dir, storage_key)
