from uuid import uuid4

import pytest
from sqlalchemy.exc import IntegrityError


def _models():
    from iptv_api import models

    return models.VodTitle, models.VodEpisode


def _episode(VodEpisode, title_id, *, number: int, storage_key: str):
    return VodEpisode(
        title_id=title_id,
        episode_number=number,
        name=f"第 {number} 集",
        storage_key=storage_key,
        original_filename=f"{storage_key}.mp4",
        content_type="video/mp4",
        size_bytes=1024,
        duration_ms=60_000,
        width=1280,
        height=720,
        video_codec="h264",
        audio_codec="aac",
        sort_order=number,
        enabled=True,
    )


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "category",
    ["movie", "tv_series", "variety", "animation", "short_drama"],
)
async def test_vod_title_accepts_supported_categories(db_session, category) -> None:
    VodTitle, _ = _models()
    title = VodTitle(
        title=f"分类-{category}-{uuid4()}",
        category=category,
        introduction="演示",
        enabled=True,
    )
    db_session.add(title)

    await db_session.flush()

    assert title.id is not None


@pytest.mark.asyncio
async def test_vod_title_rejects_unknown_category(db_session) -> None:
    VodTitle, _ = _models()
    db_session.add(
        VodTitle(title="未知分类", category="documentary", introduction="", enabled=True)
    )

    with pytest.raises(IntegrityError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_vod_episode_number_must_be_positive(db_session) -> None:
    VodTitle, VodEpisode = _models()
    title = VodTitle(title="集数检查", category="tv_series", introduction="")
    db_session.add(title)
    await db_session.flush()
    db_session.add(
        _episode(VodEpisode, title.id, number=0, storage_key=f"{uuid4()}.mp4")
    )

    with pytest.raises(IntegrityError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_episode_number_is_unique_within_title(db_session) -> None:
    VodTitle, VodEpisode = _models()
    title = VodTitle(title="重复集数", category="tv_series", introduction="")
    db_session.add(title)
    await db_session.flush()
    db_session.add_all(
        [
            _episode(VodEpisode, title.id, number=1, storage_key=f"{uuid4()}.mp4"),
            _episode(VodEpisode, title.id, number=1, storage_key=f"{uuid4()}.mp4"),
        ]
    )

    with pytest.raises(IntegrityError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_same_episode_number_is_allowed_for_different_titles(db_session) -> None:
    VodTitle, VodEpisode = _models()
    first = VodTitle(title="节目一", category="variety", introduction="")
    second = VodTitle(title="节目二", category="animation", introduction="")
    db_session.add_all([first, second])
    await db_session.flush()
    db_session.add_all(
        [
            _episode(VodEpisode, first.id, number=1, storage_key=f"{uuid4()}.mp4"),
            _episode(VodEpisode, second.id, number=1, storage_key=f"{uuid4()}.mp4"),
        ]
    )

    await db_session.flush()

