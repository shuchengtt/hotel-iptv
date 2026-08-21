"""Index diagnostic audit log retention queries."""

from alembic import op


revision = "0008_diagnostic_audit_index"
down_revision = "0007_channel_multicast_sources"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_index(
        "ix_audit_logs_action_created_at",
        "audit_logs",
        ["action", "created_at"],
    )


def downgrade() -> None:
    op.drop_index("ix_audit_logs_action_created_at", table_name="audit_logs")
