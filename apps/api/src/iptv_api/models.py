from datetime import datetime
from typing import Any
from uuid import UUID, uuid4

from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Float,
    Identity,
    Integer,
    String,
    Text,
    UniqueConstraint,
    func,
)
from sqlalchemy.dialects.postgresql import JSONB, UUID as PG_UUID
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    pass


class Timestamped:
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False
    )


class Admin(Timestamped, Base):
    __tablename__ = "admins"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    username: Mapped[str] = mapped_column(String(64), unique=True, nullable=False)
    password_hash: Mapped[str] = mapped_column(String(512), nullable=False)
    failed_login_count: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    locked_until: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class AdminSessionRecord(Base):
    __tablename__ = "admin_sessions"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    admin_id: Mapped[UUID] = mapped_column(
        ForeignKey("admins.id"), index=True, nullable=False
    )
    token_hash: Mapped[str] = mapped_column(String(64), unique=True, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )


class Asset(Timestamped, Base):
    __tablename__ = "assets"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    storage_key: Mapped[str] = mapped_column(String(255), unique=True, nullable=False)
    original_filename: Mapped[str] = mapped_column(String(255), nullable=False)
    content_type: Mapped[str] = mapped_column(String(128), nullable=False)
    size_bytes: Mapped[int] = mapped_column(Integer, nullable=False)


class DraftHotel(Timestamped, Base):
    __tablename__ = "draft_hotels"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    name: Mapped[str] = mapped_column(String(255), nullable=False)
    logo_asset_id: Mapped[UUID | None] = mapped_column(ForeignKey("assets.id"))
    welcome_message: Mapped[str] = mapped_column(String(500), nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    phone: Mapped[str] = mapped_column(String(64), default="", nullable=False)
    address: Mapped[str] = mapped_column(String(500), default="", nullable=False)
    gallery_asset_ids: Mapped[list[str]] = mapped_column(JSONB, default=list, nullable=False)


class DraftChannel(Timestamped, Base):
    __tablename__ = "draft_channels"
    __table_args__ = (
        CheckConstraint("number > 0", name="ck_draft_channels_number_positive"),
        CheckConstraint(
            "source_type IN ('hls', 'http_stream', 'rtsp')",
            name="ck_draft_channels_source_type",
        ),
        CheckConstraint(
            "source_url = '' OR "
            "(source_type = 'hls' AND source_url ~* '^https?://.*\\.m3u8([?#].*)?$') OR "
            "(source_type = 'http_stream' AND source_url ~* '^https?://') OR "
            "(source_type = 'rtsp' AND source_url ~* '^rtsp://')",
            name="ck_draft_channels_source_scheme",
        ),
        CheckConstraint(
            "source_mode IN ('unicast', 'multicast')",
            name="ck_draft_channels_source_mode",
        ),
        CheckConstraint(
            "multicast_port IS NULL OR multicast_port BETWEEN 1 AND 65535",
            name="ck_draft_channels_multicast_port",
        ),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    number: Mapped[int] = mapped_column(Integer, unique=True, nullable=False)
    name: Mapped[str] = mapped_column(String(255), nullable=False)
    slug: Mapped[str] = mapped_column(String(128), unique=True, nullable=False)
    logo_asset_id: Mapped[UUID | None] = mapped_column(ForeignKey("assets.id"))
    sort_order: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    source_type: Mapped[str] = mapped_column(String(32), default="hls", nullable=False)
    source_url: Mapped[str] = mapped_column(Text, default="", nullable=False)
    source_username: Mapped[str | None] = mapped_column(String(255))
    source_password_encrypted: Mapped[str | None] = mapped_column(Text)
    source_headers_encrypted: Mapped[dict[str, str]] = mapped_column(JSONB, default=dict, nullable=False)
    source_mode: Mapped[str] = mapped_column(String(16), default="unicast", nullable=False)
    multicast_address: Mapped[str] = mapped_column(String(45), default="", nullable=False)
    multicast_port: Mapped[int | None] = mapped_column(Integer)
    media_path: Mapped[str] = mapped_column(String(255), unique=True, nullable=False)
    # Classification taxonomy (央视频道 / 卫视频道 / 港澳台及国际频道 / 专业轮播与专题频道)
    category: Mapped[str] = mapped_column(String(64), default="未分类", nullable=False)
    subcategory: Mapped[str | None] = mapped_column(String(64))
    quality: Mapped[str | None] = mapped_column(String(8))
    meta: Mapped[dict[str, object]] = mapped_column("metadata", JSONB, default=dict, nullable=False)


class DraftAnnouncement(Timestamped, Base):
    __tablename__ = "draft_announcements"
    __table_args__ = (
        CheckConstraint("starts_at < ends_at", name="ck_draft_announcements_time_window"),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    title: Mapped[str] = mapped_column(String(255), nullable=False)
    summary: Mapped[str] = mapped_column(String(500), nullable=False)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    starts_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    ends_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    sort_order: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)


class VodTitle(Timestamped, Base):
    __tablename__ = "vod_titles"
    __table_args__ = (
        CheckConstraint(
            "category IN ('movie', 'tv_series', 'variety', 'animation', 'short_drama')",
            name="ck_vod_titles_category",
        ),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    title: Mapped[str] = mapped_column(String(255), nullable=False)
    category: Mapped[str] = mapped_column(String(32), index=True, nullable=False)
    cover_asset_id: Mapped[UUID | None] = mapped_column(ForeignKey("assets.id"))
    introduction: Mapped[str] = mapped_column(Text, default="", nullable=False)
    sort_order: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)


class VodEpisode(Timestamped, Base):
    __tablename__ = "vod_episodes"
    __table_args__ = (
        CheckConstraint(
            "episode_number > 0", name="ck_vod_episodes_number_positive"
        ),
        CheckConstraint("size_bytes > 0", name="ck_vod_episodes_size_positive"),
        CheckConstraint("duration_ms > 0", name="ck_vod_episodes_duration_positive"),
        CheckConstraint(
            "width > 0 AND height > 0", name="ck_vod_episodes_dimensions_positive"
        ),
        UniqueConstraint(
            "title_id", "episode_number", name="uq_vod_episodes_title_number"
        ),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    title_id: Mapped[UUID] = mapped_column(
        ForeignKey("vod_titles.id", ondelete="CASCADE"), index=True, nullable=False
    )
    episode_number: Mapped[int] = mapped_column(Integer, nullable=False)
    name: Mapped[str] = mapped_column(String(255), nullable=False)
    storage_key: Mapped[str] = mapped_column(String(255), unique=True, nullable=False)
    original_filename: Mapped[str] = mapped_column(String(255), nullable=False)
    content_type: Mapped[str] = mapped_column(String(128), nullable=False)
    size_bytes: Mapped[int] = mapped_column(BigInteger, nullable=False)
    duration_ms: Mapped[int] = mapped_column(BigInteger, nullable=False)
    width: Mapped[int] = mapped_column(Integer, nullable=False)
    height: Mapped[int] = mapped_column(Integer, nullable=False)
    video_codec: Mapped[str] = mapped_column(String(32), nullable=False)
    audio_codec: Mapped[str] = mapped_column(String(32), nullable=False)
    sort_order: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)


class PublishedVersion(Base):
    __tablename__ = "published_versions"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    version: Mapped[int] = mapped_column(
        Integer, Identity(start=1, always=True), unique=True, nullable=False
    )
    public_payload: Mapped[dict[str, Any]] = mapped_column(JSONB, nullable=False)
    private_source_payload_encrypted: Mapped[dict[str, Any]] = mapped_column(JSONB, nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )


class CurrentPublishedVersion(Base):
    __tablename__ = "current_published_version"
    __table_args__ = (
        CheckConstraint("singleton", name="ck_current_published_version_singleton"),
    )

    singleton: Mapped[bool] = mapped_column(Boolean, primary_key=True, default=True)
    published_version_id: Mapped[UUID] = mapped_column(
        ForeignKey("published_versions.id"), unique=True, nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False
    )


class Terminal(Timestamped, Base):
    __tablename__ = "terminals"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    installation_id: Mapped[str] = mapped_column(String(255), unique=True, nullable=False)
    token_hash: Mapped[str] = mapped_column(String(512), nullable=False)
    ip_address: Mapped[str | None] = mapped_column(String(64))
    android_version: Mapped[str | None] = mapped_column(String(64))
    app_version: Mapped[str | None] = mapped_column(String(64))
    current_channel_id: Mapped[UUID | None] = mapped_column(
        PG_UUID(as_uuid=True), index=True
    )
    configuration_version: Mapped[int | None] = mapped_column(Integer)
    last_seen_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class StreamRuntime(Timestamped, Base):
    __tablename__ = "stream_runtimes"
    __table_args__ = (
        CheckConstraint(
            "state IN ('disabled', 'starting', 'running', 'reconnecting', 'error')",
            name="ck_stream_runtimes_state",
        ),
        CheckConstraint(
            "processing_profile IN ('copy', 'audio_transcode', 'audio_resync')",
            name="ck_stream_runtimes_processing_profile",
        ),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    channel_id: Mapped[UUID] = mapped_column(ForeignKey("draft_channels.id"), unique=True, nullable=False)
    state: Mapped[str] = mapped_column(String(32), default="disabled", nullable=False)
    retry_count: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    last_error: Mapped[str | None] = mapped_column(Text)
    processing_profile: Mapped[str] = mapped_column(
        String(32), default="copy", server_default="copy", nullable=False
    )
    input_video_codec: Mapped[str | None] = mapped_column(String(32))
    input_audio_codec: Mapped[str | None] = mapped_column(String(32))
    output_video_codec: Mapped[str | None] = mapped_column(String(32))
    output_audio_codec: Mapped[str | None] = mapped_column(String(32))
    width: Mapped[int | None] = mapped_column(Integer)
    height: Mapped[int | None] = mapped_column(Integer)
    frame_rate: Mapped[float | None] = mapped_column(Float)
    bitrate_bps: Mapped[int | None] = mapped_column(BigInteger)
    gop_seconds: Mapped[float | None] = mapped_column(Float)
    av_offset_ms: Mapped[int | None] = mapped_column(Integer)
    hls_ready: Mapped[bool] = mapped_column(
        Boolean, default=False, server_default="false", nullable=False
    )
    recent_log: Mapped[str | None] = mapped_column(Text)
    last_started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    last_stopped_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class AuditLog(Base):
    __tablename__ = "audit_logs"

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    actor_admin_id: Mapped[UUID | None] = mapped_column(ForeignKey("admins.id"))
    channel_id: Mapped[UUID | None] = mapped_column(ForeignKey("draft_channels.id"))
    terminal_id: Mapped[UUID | None] = mapped_column(ForeignKey("terminals.id"))
    level: Mapped[str] = mapped_column(String(32), default="info", nullable=False)
    action: Mapped[str] = mapped_column(String(128), nullable=False)
    details: Mapped[dict[str, Any]] = mapped_column(JSONB, default=dict, nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
