"""Normalize the CCTV1-CCTV10 draft channel scope without publishing it."""

from alembic import op


revision = "0011_normalize_cctv_scope"
down_revision = "0010_live_stream_health"
branch_labels = None
depends_on = None


TARGET_SLUGS = tuple(f"cctv{number}" for number in range(1, 11))


def upgrade() -> None:
    target_list = ", ".join(f"'{slug}'" for slug in TARGET_SLUGS)
    op.execute(
        f"""
        WITH params AS (
            SELECT COALESCE(MAX(number), 0) + 10000 AS base
            FROM draft_channels
        ), affected AS (
            SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS ordinal
            FROM draft_channels
            WHERE slug IN ({target_list}, 'cctv5plus')
               OR number BETWEEN 1 AND 10
               OR number = 55
        )
        UPDATE draft_channels AS channel
        SET number = params.base + affected.ordinal
        FROM affected, params
        WHERE channel.id = affected.id
        """
    )
    op.execute(
        """
        INSERT INTO draft_channels
            (id, number, name, slug, sort_order, enabled, source_type, source_url, media_path)
        SELECT gen_random_uuid(), channel.number, channel.name, channel.slug,
               channel.number, true, 'hls', '', '/live/' || channel.slug
        FROM (VALUES
            (1, 'CCTV-1 综合', 'cctv1'),
            (2, 'CCTV-2 财经', 'cctv2'),
            (3, 'CCTV-3 综艺', 'cctv3'),
            (4, 'CCTV-4 中文国际', 'cctv4'),
            (5, 'CCTV-5 体育', 'cctv5'),
            (6, 'CCTV-6 电影', 'cctv6'),
            (7, 'CCTV-7 国防军事', 'cctv7'),
            (8, 'CCTV-8 电视剧', 'cctv8'),
            (9, 'CCTV-9 纪录', 'cctv9'),
            (10, 'CCTV-10 科教', 'cctv10')
        ) AS channel(number, name, slug)
        WHERE NOT EXISTS (
            SELECT 1 FROM draft_channels existing WHERE existing.slug = channel.slug
        )
        """
    )
    op.execute(
        f"""
        UPDATE draft_channels
        SET number = CAST(SUBSTRING(slug FROM 5) AS integer),
            sort_order = CAST(SUBSTRING(slug FROM 5) AS integer),
            enabled = true,
            updated_at = CURRENT_TIMESTAMP
        WHERE slug IN ({target_list})
        """
    )
    op.execute(
        """
        UPDATE draft_channels
        SET number = 55,
            enabled = false,
            updated_at = CURRENT_TIMESTAMP
        WHERE slug = 'cctv5plus'
        """
    )
    op.execute(
        f"""
        UPDATE draft_channels
        SET enabled = false,
            updated_at = CURRENT_TIMESTAMP
        WHERE slug NOT IN ({target_list})
        """
    )


def downgrade() -> None:
    # The previous channel numbers and enabled flags are not recoverable without
    # overwriting administrator edits. Published versions remain the rollback source.
    pass
