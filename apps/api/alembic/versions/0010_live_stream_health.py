"""Add live stream health and bounded diagnostic fields."""

from alembic import op
import sqlalchemy as sa


revision = "0010_live_stream_health"
down_revision = "0009_local_vod"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "stream_runtimes",
        sa.Column(
            "processing_profile",
            sa.String(length=32),
            nullable=False,
            server_default="copy",
        ),
    )
    op.add_column(
        "stream_runtimes",
        sa.Column("input_video_codec", sa.String(length=32), nullable=True),
    )
    op.add_column(
        "stream_runtimes",
        sa.Column("input_audio_codec", sa.String(length=32), nullable=True),
    )
    op.add_column(
        "stream_runtimes",
        sa.Column("output_video_codec", sa.String(length=32), nullable=True),
    )
    op.add_column(
        "stream_runtimes",
        sa.Column("output_audio_codec", sa.String(length=32), nullable=True),
    )
    op.add_column(
        "stream_runtimes", sa.Column("width", sa.Integer(), nullable=True)
    )
    op.add_column(
        "stream_runtimes", sa.Column("height", sa.Integer(), nullable=True)
    )
    op.add_column(
        "stream_runtimes", sa.Column("frame_rate", sa.Float(), nullable=True)
    )
    op.add_column(
        "stream_runtimes", sa.Column("bitrate_bps", sa.BigInteger(), nullable=True)
    )
    op.add_column(
        "stream_runtimes", sa.Column("gop_seconds", sa.Float(), nullable=True)
    )
    op.add_column(
        "stream_runtimes", sa.Column("av_offset_ms", sa.Integer(), nullable=True)
    )
    op.add_column(
        "stream_runtimes",
        sa.Column(
            "hls_ready",
            sa.Boolean(),
            nullable=False,
            server_default=sa.false(),
        ),
    )
    op.add_column(
        "stream_runtimes", sa.Column("recent_log", sa.Text(), nullable=True)
    )
    op.create_check_constraint(
        "ck_stream_runtimes_processing_profile",
        "stream_runtimes",
        "processing_profile IN ('copy', 'audio_transcode', 'audio_resync')",
    )


def downgrade() -> None:
    op.drop_constraint(
        "ck_stream_runtimes_processing_profile",
        "stream_runtimes",
        type_="check",
    )
    for column in (
        "recent_log",
        "hls_ready",
        "av_offset_ms",
        "gop_seconds",
        "bitrate_bps",
        "frame_rate",
        "height",
        "width",
        "output_audio_codec",
        "output_video_codec",
        "input_audio_codec",
        "input_video_codec",
        "processing_profile",
    ):
        op.drop_column("stream_runtimes", column)
