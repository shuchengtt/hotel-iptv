from pathlib import Path
from uuid import uuid4

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select

from iptv_api.main import app
from iptv_api.models import (
    Admin,
    Asset,
    CurrentPublishedVersion,
    PublishedVersion,
    VodEpisode,
    VodTitle,
)
from iptv_api.services.vod_media import (
    StoredVodMedia,
    VodMediaError,
    VodMediaInfo,
)


class FakeVodStorage:
    def __init__(self, root: Path) -> None:
        self.root = root
        self.deleted: list[str] = []
        self.error: VodMediaError | None = None

    def store(self, source, original_filename: str, content_type: str) -> StoredVodMedia:
        if self.error is not None:
            raise self.error
        source.read()
        storage_key = f"{uuid4()}.mp4"
        destination = self.root / "media" / storage_key
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(b"accepted-media")
        return StoredVodMedia(
            storage_key=storage_key,
            size_bytes=14,
            info=VodMediaInfo(
                duration_ms=90_000,
                width=1920,
                height=1080,
                video_codec="h264",
                audio_codec="aac",
            ),
        )

    def delete(self, storage_key: str) -> None:
        self.deleted.append(storage_key)
        (self.root / "media" / storage_key).unlink(missing_ok=True)


@pytest_asyncio.fixture
async def vod_admin_client(db_session, tmp_path):
    from argon2 import PasswordHasher
    from iptv_api.routes import admin_vod

    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    original_password_hash = admin.password_hash
    original_pointer = await db_session.scalar(
        select(CurrentPublishedVersion).where(CurrentPublishedVersion.singleton.is_(True))
    )
    original_published_version_id = (
        original_pointer.published_version_id if original_pointer is not None else None
    )
    admin.password_hash = PasswordHasher().hash("correct-password")
    await db_session.execute(delete(VodEpisode))
    await db_session.execute(delete(VodTitle))
    await db_session.commit()

    storage = FakeVodStorage(tmp_path)
    app.dependency_overrides[admin_vod.get_vod_storage] = lambda: storage
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        login = await client.post(
            "/api/v1/admin/auth/login",
            json={"username": "admin", "password": "correct-password"},
        )
        assert login.status_code == 200
        client.headers["X-CSRF-Token"] = login.json()["csrf_token"]
        yield client, storage

    app.dependency_overrides.pop(admin_vod.get_vod_storage, None)
    await db_session.rollback()
    await db_session.execute(delete(VodEpisode))
    await db_session.execute(delete(VodTitle))
    admin = await db_session.get(Admin, admin.id)
    assert admin is not None
    admin.password_hash = original_password_hash
    pointer = await db_session.scalar(
        select(CurrentPublishedVersion).where(CurrentPublishedVersion.singleton.is_(True))
    )
    if original_published_version_id is None:
        if pointer is not None:
            await db_session.delete(pointer)
    elif pointer is None:
        db_session.add(
            CurrentPublishedVersion(
                singleton=True,
                published_version_id=original_published_version_id,
            )
        )
    else:
        pointer.published_version_id = original_published_version_id
    await db_session.commit()


async def _create_title(client, **overrides):
    payload = {
        "title": "本地电影",
        "category": "movie",
        "cover_asset_id": None,
        "introduction": "演示介绍",
        "sort_order": 10,
        "enabled": True,
    }
    payload.update(overrides)
    return await client.post("/api/v1/admin/draft/vod/titles", json=payload)


async def _upload_episode(client, title_id: str, number: int = 1):
    return await client.post(
        f"/api/v1/admin/draft/vod/titles/{title_id}/episodes",
        data={
            "episode_number": str(number),
            "name": f"第 {number} 集",
            "sort_order": str(number),
            "enabled": "true",
        },
        files={"file": (f"episode-{number}.mp4", b"fake", "video/mp4")},
    )


@pytest.mark.asyncio
async def test_vod_routes_require_admin_authentication() -> None:
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        response = await client.get("/api/v1/admin/draft/vod/titles")

    assert response.status_code == 401


@pytest.mark.asyncio
async def test_title_crud_is_nested_and_deterministically_ordered(
    vod_admin_client,
) -> None:
    client, _ = vod_admin_client
    later = await _create_title(client, title="后显示", sort_order=20)
    earlier = await _create_title(
        client, title="先显示", category="animation", sort_order=10
    )
    assert later.status_code == 201
    assert earlier.status_code == 201

    listed = await client.get("/api/v1/admin/draft/vod/titles")
    assert listed.status_code == 200
    assert [item["title"] for item in listed.json()] == ["先显示", "后显示"]
    assert listed.json()[0]["episodes"] == []
    assert listed.json()[0]["created_at"]
    assert listed.json()[0]["updated_at"]

    title_id = earlier.json()["id"]
    updated = await client.patch(
        f"/api/v1/admin/draft/vod/titles/{title_id}",
        json={"title": "动漫演示", "enabled": False},
    )
    assert updated.status_code == 200
    assert updated.json()["title"] == "动漫演示"
    assert updated.json()["enabled"] is False


@pytest.mark.asyncio
async def test_title_rejects_invalid_category_and_unknown_cover(
    vod_admin_client,
) -> None:
    client, _ = vod_admin_client
    invalid = await _create_title(client, category="documentary")
    missing_cover = await _create_title(client, cover_asset_id=str(uuid4()))

    assert invalid.status_code == 422
    assert missing_cover.status_code == 422
    assert "封面图片不存在" in missing_cover.text


@pytest.mark.asyncio
async def test_episode_upload_returns_detected_metadata_and_media_url(
    vod_admin_client,
) -> None:
    client, _ = vod_admin_client
    title = await _create_title(client)
    uploaded = await _upload_episode(client, title.json()["id"])

    assert uploaded.status_code == 201
    body = uploaded.json()
    assert body["episode_number"] == 1
    assert body["duration_ms"] == 90_000
    assert body["width"] == 1920
    assert body["height"] == 1080
    assert body["video_codec"] == "h264"
    assert body["audio_codec"] == "aac"
    assert body["media_url"].startswith("/vod-media/")
    assert body["media_url"].endswith(".mp4")


@pytest.mark.asyncio
async def test_episode_upload_maps_media_validation_and_duplicate_conflicts(
    vod_admin_client,
) -> None:
    client, storage = vod_admin_client
    title = await _create_title(client)
    title_id = title.json()["id"]
    first = await _upload_episode(client, title_id)
    duplicate = await _upload_episode(client, title_id)
    storage.error = VodMediaError("单集视频不能超过 4 GB")
    oversized = await _upload_episode(client, title_id, number=2)

    assert first.status_code == 201
    assert duplicate.status_code == 409
    assert oversized.status_code == 422
    assert "4 GB" in oversized.text


@pytest.mark.asyncio
async def test_episode_patch_storage_usage_and_unpublished_delete(
    vod_admin_client,
) -> None:
    client, storage = vod_admin_client
    title = await _create_title(client)
    uploaded = await _upload_episode(client, title.json()["id"])
    episode_id = uploaded.json()["id"]
    updated = await client.patch(
        f"/api/v1/admin/draft/vod/episodes/{episode_id}",
        json={"name": "正片", "episode_number": 2, "enabled": False},
    )
    usage = await client.get("/api/v1/admin/draft/vod/storage")
    deleted = await client.delete(
        f"/api/v1/admin/draft/vod/episodes/{episode_id}"
    )

    assert updated.status_code == 200
    assert updated.json()["name"] == "正片"
    assert updated.json()["episode_number"] == 2
    assert usage.json() == {"used_bytes": 14, "episode_count": 1}
    assert deleted.status_code == 204
    assert len(storage.deleted) == 1


@pytest.mark.asyncio
async def test_currently_published_title_and_episode_cannot_be_deleted(
    vod_admin_client, db_session
) -> None:
    client, _ = vod_admin_client
    title = await _create_title(client)
    uploaded = await _upload_episode(client, title.json()["id"])
    title_id = title.json()["id"]
    episode_id = uploaded.json()["id"]
    version = PublishedVersion(
        public_payload={
            "vod": [
                {
                    "id": title_id,
                    "episodes": [{"id": episode_id}],
                }
            ]
        },
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(version)
    await db_session.flush()
    pointer = await db_session.scalar(
        select(CurrentPublishedVersion).where(CurrentPublishedVersion.singleton.is_(True))
    )
    if pointer is None:
        db_session.add(
            CurrentPublishedVersion(singleton=True, published_version_id=version.id)
        )
    else:
        pointer.published_version_id = version.id
    await db_session.commit()

    episode_delete = await client.delete(
        f"/api/v1/admin/draft/vod/episodes/{episode_id}"
    )
    title_delete = await client.delete(
        f"/api/v1/admin/draft/vod/titles/{title_id}"
    )

    assert episode_delete.status_code == 409
    assert title_delete.status_code == 409
    assert "统一发布" in episode_delete.text


@pytest.mark.asyncio
async def test_unpublished_title_delete_removes_all_episode_files(
    vod_admin_client,
) -> None:
    client, storage = vod_admin_client
    title = await _create_title(client)
    title_id = title.json()["id"]
    await _upload_episode(client, title_id, 1)
    await _upload_episode(client, title_id, 2)

    deleted = await client.delete(f"/api/v1/admin/draft/vod/titles/{title_id}")

    assert deleted.status_code == 204
    assert len(storage.deleted) == 2

