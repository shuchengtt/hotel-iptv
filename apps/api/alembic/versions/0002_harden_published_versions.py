"""Make published snapshots append-only."""

from alembic import op


revision = "0002_harden_published_versions"
down_revision = "0001_initial"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        "ALTER TABLE published_versions "
        "ALTER COLUMN version SET GENERATED ALWAYS"
    )
    op.execute(
        """
        CREATE FUNCTION prevent_published_version_mutation()
        RETURNS trigger AS $$
        BEGIN
            RAISE EXCEPTION 'published_versions are immutable';
        END;
        $$ LANGUAGE plpgsql;
        """
    )
    op.execute(
        """
        CREATE TRIGGER prevent_published_version_mutation
        BEFORE UPDATE OR DELETE ON published_versions
        FOR EACH ROW EXECUTE FUNCTION prevent_published_version_mutation();
        """
    )


def downgrade() -> None:
    op.execute(
        "DROP TRIGGER prevent_published_version_mutation ON published_versions"
    )
    op.execute("DROP FUNCTION prevent_published_version_mutation()")
