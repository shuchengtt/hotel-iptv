"""Decouple terminal playback state from mutable draft channels."""

from alembic import op


revision = "0005_terminal_published_channel"
down_revision = "0004_admin_sessions"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        "ALTER TABLE terminals "
        "DROP CONSTRAINT IF EXISTS terminals_current_channel_id_fkey"
    )
    op.create_index(
        "ix_terminals_current_channel_id",
        "terminals",
        ["current_channel_id"],
        unique=False,
    )


def downgrade() -> None:
    op.drop_index("ix_terminals_current_channel_id", table_name="terminals")
    # Old snapshots can outlive draft rows, so preserve them during rollback.
    op.execute(
        "ALTER TABLE terminals ADD CONSTRAINT terminals_current_channel_id_fkey "
        "FOREIGN KEY (current_channel_id) REFERENCES draft_channels(id) NOT VALID"
    )
