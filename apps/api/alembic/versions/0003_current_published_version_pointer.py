"""Move current-version state out of immutable snapshots."""

from alembic import op


revision = "0003_current_version_pointer"
down_revision = "0002_harden_published_versions"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        """
        CREATE TABLE current_published_version (
            singleton boolean PRIMARY KEY DEFAULT true,
            published_version_id uuid NOT NULL UNIQUE
                REFERENCES published_versions(id),
            updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
            CONSTRAINT ck_current_published_version_singleton CHECK (singleton)
        )
        """
    )
    op.execute(
        """
        DO $$
        BEGIN
            IF EXISTS (
                SELECT 1
                FROM information_schema.columns
                WHERE table_schema = current_schema()
                  AND table_name = 'published_versions'
                  AND column_name = 'is_current'
            ) THEN
                INSERT INTO current_published_version (singleton, published_version_id)
                SELECT true, id
                FROM published_versions
                WHERE is_current
                ON CONFLICT (singleton) DO NOTHING;
            END IF;
        END $$;
        """
    )
    op.execute("DROP INDEX IF EXISTS uq_published_versions_current")
    op.execute("ALTER TABLE published_versions DROP COLUMN IF EXISTS is_current")


def downgrade() -> None:
    op.execute(
        "DROP TRIGGER prevent_published_version_mutation ON published_versions"
    )
    op.execute(
        "ALTER TABLE published_versions "
        "ADD COLUMN is_current boolean NOT NULL DEFAULT false"
    )
    op.execute(
        """
        UPDATE published_versions
        SET is_current = true
        FROM current_published_version
        WHERE published_versions.id = current_published_version.published_version_id
        """
    )
    op.create_index(
        "uq_published_versions_current",
        "published_versions",
        ["is_current"],
        unique=True,
        postgresql_where="is_current",
    )
    op.drop_table("current_published_version")
    op.execute(
        """
        CREATE TRIGGER prevent_published_version_mutation
        BEFORE UPDATE OR DELETE ON published_versions
        FOR EACH ROW EXECUTE FUNCTION prevent_published_version_mutation();
        """
    )
