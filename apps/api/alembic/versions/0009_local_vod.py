"""Add local video-on-demand title and episode tables."""

from alembic import op
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql


revision = "0009_local_vod"
down_revision = "0008_diagnostic_audit_index"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "vod_titles",
        sa.Column("id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("title", sa.String(length=255), nullable=False),
        sa.Column("category", sa.String(length=32), nullable=False),
        sa.Column("cover_asset_id", postgresql.UUID(as_uuid=True), nullable=True),
        sa.Column("introduction", sa.Text(), nullable=False, server_default=""),
        sa.Column("sort_order", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.CheckConstraint(
            "category IN ('movie', 'tv_series', 'variety', 'animation', 'short_drama')",
            name="ck_vod_titles_category",
        ),
        sa.ForeignKeyConstraint(["cover_asset_id"], ["assets.id"]),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_vod_titles_category", "vod_titles", ["category"])

    op.create_table(
        "vod_episodes",
        sa.Column("id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("title_id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("episode_number", sa.Integer(), nullable=False),
        sa.Column("name", sa.String(length=255), nullable=False),
        sa.Column("storage_key", sa.String(length=255), nullable=False),
        sa.Column("original_filename", sa.String(length=255), nullable=False),
        sa.Column("content_type", sa.String(length=128), nullable=False),
        sa.Column("size_bytes", sa.BigInteger(), nullable=False),
        sa.Column("duration_ms", sa.BigInteger(), nullable=False),
        sa.Column("width", sa.Integer(), nullable=False),
        sa.Column("height", sa.Integer(), nullable=False),
        sa.Column("video_codec", sa.String(length=32), nullable=False),
        sa.Column("audio_codec", sa.String(length=32), nullable=False),
        sa.Column("sort_order", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.true()),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.CheckConstraint(
            "episode_number > 0", name="ck_vod_episodes_number_positive"
        ),
        sa.CheckConstraint("size_bytes > 0", name="ck_vod_episodes_size_positive"),
        sa.CheckConstraint(
            "duration_ms > 0", name="ck_vod_episodes_duration_positive"
        ),
        sa.CheckConstraint(
            "width > 0 AND height > 0", name="ck_vod_episodes_dimensions_positive"
        ),
        sa.ForeignKeyConstraint(
            ["title_id"], ["vod_titles.id"], ondelete="CASCADE"
        ),
        sa.PrimaryKeyConstraint("id"),
        sa.UniqueConstraint("storage_key"),
        sa.UniqueConstraint(
            "title_id", "episode_number", name="uq_vod_episodes_title_number"
        ),
    )
    op.create_index("ix_vod_episodes_title_id", "vod_episodes", ["title_id"])


def downgrade() -> None:
    op.drop_index("ix_vod_episodes_title_id", table_name="vod_episodes")
    op.drop_table("vod_episodes")
    op.drop_index("ix_vod_titles_category", table_name="vod_titles")
    op.drop_table("vod_titles")
