"""Add selectable multicast source settings to draft channels."""

from alembic import op
import sqlalchemy as sa


revision = "0007_channel_multicast_sources"
down_revision = "0006_channel_classification"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "draft_channels",
        sa.Column(
            "source_mode",
            sa.String(length=16),
            nullable=False,
            server_default="unicast",
        ),
    )
    op.add_column(
        "draft_channels",
        sa.Column(
            "multicast_address",
            sa.String(length=45),
            nullable=False,
            server_default="",
        ),
    )
    op.add_column(
        "draft_channels",
        sa.Column("multicast_port", sa.Integer(), nullable=True),
    )
    op.create_check_constraint(
        "ck_draft_channels_source_mode",
        "draft_channels",
        "source_mode IN ('unicast', 'multicast')",
    )
    op.create_check_constraint(
        "ck_draft_channels_multicast_port",
        "draft_channels",
        "multicast_port IS NULL OR multicast_port BETWEEN 1 AND 65535",
    )


def downgrade() -> None:
    op.drop_constraint(
        "ck_draft_channels_multicast_port",
        "draft_channels",
        type_="check",
    )
    op.drop_constraint(
        "ck_draft_channels_source_mode",
        "draft_channels",
        type_="check",
    )
    op.drop_column("draft_channels", "multicast_port")
    op.drop_column("draft_channels", "multicast_address")
    op.drop_column("draft_channels", "source_mode")
