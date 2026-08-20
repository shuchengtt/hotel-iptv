"""Add channel classification columns (category / subcategory / quality / metadata).

These columns let the IPTV system group draft channels according to the
taxonomy: 央视频道 / 卫视频道 / 港澳台及国际频道 / 专业轮播与专题频道,
each with an optional subcategory and a quality tag (FHD/HD/SD).
"""

from alembic import op
import sqlalchemy as sa


revision = "0006_channel_classification"
down_revision = "0005_terminal_published_channel"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        "ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS category varchar(64) NOT NULL DEFAULT '未分类'"
    )
    op.execute(
        "ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS subcategory varchar(64)"
    )
    op.execute(
        "ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS quality varchar(8)"
    )
    op.execute(
        "ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS metadata jsonb NOT NULL DEFAULT '{}'::jsonb"
    )
    op.create_index(
        "ix_draft_channels_category", "draft_channels", ["category"], unique=False
    )
    op.create_index(
        "ix_draft_channels_subcategory",
        "draft_channels",
        ["subcategory"],
        unique=False,
    )


def downgrade() -> None:
    op.drop_index("ix_draft_channels_subcategory", table_name="draft_channels")
    op.drop_index("ix_draft_channels_category", table_name="draft_channels")
    op.execute("ALTER TABLE draft_channels DROP COLUMN IF EXISTS metadata")
    op.execute("ALTER TABLE draft_channels DROP COLUMN IF EXISTS quality")
    op.execute("ALTER TABLE draft_channels DROP COLUMN IF EXISTS subcategory")
    op.execute("ALTER TABLE draft_channels DROP COLUMN IF EXISTS category")
