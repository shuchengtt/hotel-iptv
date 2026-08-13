"""Create initial IPTV persistence tables and seed metadata."""

import os
from uuid import uuid4

from alembic import op
from argon2 import PasswordHasher
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql


revision = "0001_initial"
down_revision = None
branch_labels = None
depends_on = None


UTC_NOW = sa.text("CURRENT_TIMESTAMP")
BOOTSTRAP_PASSWORD_PLACEHOLDERS = {
    "replace-before-first-migration",
    "change-me",
    "changeme",
    "password",
}


def _require_bootstrap_password(value: str | None) -> str:
    password = (value or "").strip()
    if not password or password.lower() in BOOTSTRAP_PASSWORD_PLACEHOLDERS:
        raise RuntimeError(
            "ADMIN_BOOTSTRAP_PASSWORD must be a non-placeholder value before the first migration"
        )
    return password


def _id_column() -> sa.Column:
    return sa.Column("id", postgresql.UUID(as_uuid=True), primary_key=True, nullable=False)


def upgrade() -> None:
    op.create_table(
        "admins",
        _id_column(),
        sa.Column("username", sa.String(length=64), nullable=False),
        sa.Column("password_hash", sa.String(length=512), nullable=False),
        sa.Column("failed_login_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("locked_until", sa.DateTime(timezone=True)),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.UniqueConstraint("username", name="uq_admins_username"),
    )
    op.create_table(
        "assets",
        _id_column(),
        sa.Column("storage_key", sa.String(length=255), nullable=False),
        sa.Column("original_filename", sa.String(length=255), nullable=False),
        sa.Column("content_type", sa.String(length=128), nullable=False),
        sa.Column("size_bytes", sa.Integer(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.UniqueConstraint("storage_key", name="uq_assets_storage_key"),
    )
    op.create_table(
        "draft_hotels",
        _id_column(),
        sa.Column("name", sa.String(length=255), nullable=False),
        sa.Column("logo_asset_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("assets.id")),
        sa.Column("welcome_message", sa.String(length=500), nullable=False),
        sa.Column("description", sa.Text(), nullable=False, server_default=""),
        sa.Column("phone", sa.String(length=64), nullable=False, server_default=""),
        sa.Column("address", sa.String(length=500), nullable=False, server_default=""),
        sa.Column("gallery_asset_ids", postgresql.JSONB(), nullable=False, server_default=sa.text("'[]'::jsonb")),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
    )
    op.create_table(
        "draft_channels",
        _id_column(),
        sa.Column("number", sa.Integer(), nullable=False),
        sa.Column("name", sa.String(length=255), nullable=False),
        sa.Column("slug", sa.String(length=128), nullable=False),
        sa.Column("logo_asset_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("assets.id")),
        sa.Column("sort_order", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("source_type", sa.String(length=32), nullable=False, server_default="hls"),
        sa.Column("source_url", sa.Text(), nullable=False, server_default=""),
        sa.Column("source_username", sa.String(length=255)),
        sa.Column("source_password_encrypted", sa.Text()),
        sa.Column("source_headers_encrypted", postgresql.JSONB(), nullable=False, server_default=sa.text("'{}'::jsonb")),
        sa.Column("media_path", sa.String(length=255), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.CheckConstraint("number > 0", name="ck_draft_channels_number_positive"),
        sa.CheckConstraint("source_type IN ('hls', 'http_stream', 'rtsp')", name="ck_draft_channels_source_type"),
        sa.CheckConstraint(
            "source_url = '' OR "
            "(source_type = 'hls' AND source_url ~* '^https?://.*\\.m3u8([?#].*)?$') OR "
            "(source_type = 'http_stream' AND source_url ~* '^https?://') OR "
            "(source_type = 'rtsp' AND source_url ~* '^rtsp://')",
            name="ck_draft_channels_source_scheme",
        ),
        sa.UniqueConstraint("number", name="uq_draft_channels_number"),
        sa.UniqueConstraint("slug", name="uq_draft_channels_slug"),
        sa.UniqueConstraint("media_path", name="uq_draft_channels_media_path"),
    )
    op.create_table(
        "draft_announcements",
        _id_column(),
        sa.Column("title", sa.String(length=255), nullable=False),
        sa.Column("summary", sa.String(length=500), nullable=False),
        sa.Column("content", sa.Text(), nullable=False),
        sa.Column("starts_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("ends_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("sort_order", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.true()),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.CheckConstraint("starts_at < ends_at", name="ck_draft_announcements_time_window"),
    )
    op.create_table(
        "published_versions",
        _id_column(),
        sa.Column("version", sa.Integer(), sa.Identity(start=1, always=True), nullable=False),
        sa.Column("public_payload", postgresql.JSONB(), nullable=False),
        sa.Column("private_source_payload_encrypted", postgresql.JSONB(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.UniqueConstraint("version", name="uq_published_versions_version"),
    )
    op.create_table(
        "terminals",
        _id_column(),
        sa.Column("installation_id", sa.String(length=255), nullable=False),
        sa.Column("token_hash", sa.String(length=512), nullable=False),
        sa.Column("ip_address", sa.String(length=64)),
        sa.Column("android_version", sa.String(length=64)),
        sa.Column("app_version", sa.String(length=64)),
        sa.Column("current_channel_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("draft_channels.id")),
        sa.Column("configuration_version", sa.Integer()),
        sa.Column("last_seen_at", sa.DateTime(timezone=True)),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.UniqueConstraint("installation_id", name="uq_terminals_installation_id"),
    )
    op.create_table(
        "stream_runtimes",
        _id_column(),
        sa.Column("channel_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("draft_channels.id"), nullable=False),
        sa.Column("state", sa.String(length=32), nullable=False, server_default="disabled"),
        sa.Column("retry_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("last_error", sa.Text()),
        sa.Column("last_started_at", sa.DateTime(timezone=True)),
        sa.Column("last_stopped_at", sa.DateTime(timezone=True)),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
        sa.CheckConstraint(
            "state IN ('disabled', 'starting', 'running', 'reconnecting', 'error')",
            name="ck_stream_runtimes_state",
        ),
        sa.UniqueConstraint("channel_id", name="uq_stream_runtimes_channel_id"),
    )
    op.create_table(
        "audit_logs",
        _id_column(),
        sa.Column("actor_admin_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("admins.id")),
        sa.Column("channel_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("draft_channels.id")),
        sa.Column("terminal_id", postgresql.UUID(as_uuid=True), sa.ForeignKey("terminals.id")),
        sa.Column("level", sa.String(length=32), nullable=False, server_default="info"),
        sa.Column("action", sa.String(length=128), nullable=False),
        sa.Column("details", postgresql.JSONB(), nullable=False, server_default=sa.text("'{}'::jsonb")),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=UTC_NOW),
    )

    bootstrap_password = _require_bootstrap_password(
        os.environ.get("ADMIN_BOOTSTRAP_PASSWORD")
    )
    bootstrap_username = os.environ.get("ADMIN_BOOTSTRAP_USERNAME", "admin")
    op.bulk_insert(
        sa.table(
            "admins",
            sa.column("id", postgresql.UUID(as_uuid=True)),
            sa.column("username", sa.String()),
            sa.column("password_hash", sa.String()),
        ),
        [
            {
                "id": uuid4(),
                "username": bootstrap_username,
                "password_hash": PasswordHasher().hash(bootstrap_password),
            }
        ],
    )
    op.bulk_insert(
        sa.table(
            "draft_hotels",
            sa.column("id", postgresql.UUID(as_uuid=True)),
            sa.column("name", sa.String()),
            sa.column("welcome_message", sa.String()),
        ),
        [{"id": uuid4(), "name": "酒店 IPTV", "welcome_message": "欢迎入住"}],
    )
    channel_rows = [
        (1, "CCTV-1 综合", "cctv1", "/live/cctv1"),
        (2, "CCTV-2 财经", "cctv2", "/live/cctv2"),
        (4, "CCTV-4 中文国际", "cctv4", "/live/cctv4"),
        (5, "CCTV-5 体育", "cctv5", "/live/cctv5"),
        (6, "CCTV-5+ 体育赛事", "cctv5plus", "/live/cctv5plus"),
        (7, "CCTV-6 电影", "cctv6", "/live/cctv6"),
        (8, "CCTV-8 电视剧", "cctv8", "/live/cctv8"),
        (13, "CCTV-13 新闻", "cctv13", "/live/cctv13"),
    ]
    op.bulk_insert(
        sa.table(
            "draft_channels",
            sa.column("id", postgresql.UUID(as_uuid=True)),
            sa.column("number", sa.Integer()),
            sa.column("name", sa.String()),
            sa.column("slug", sa.String()),
            sa.column("sort_order", sa.Integer()),
            sa.column("enabled", sa.Boolean()),
            sa.column("source_type", sa.String()),
            sa.column("source_url", sa.Text()),
            sa.column("media_path", sa.String()),
        ),
        [
            {
                "id": uuid4(),
                "number": number,
                "name": name,
                "slug": slug,
                "sort_order": position,
                "enabled": False,
                "source_type": "hls",
                "source_url": "",
                "media_path": media_path,
            }
            for position, (number, name, slug, media_path) in enumerate(channel_rows, start=1)
        ],
    )


def downgrade() -> None:
    op.drop_table("audit_logs")
    op.drop_table("stream_runtimes")
    op.drop_table("terminals")
    op.drop_table("published_versions")
    op.drop_table("draft_announcements")
    op.drop_table("draft_channels")
    op.drop_table("draft_hotels")
    op.drop_table("assets")
    op.drop_table("admins")
