from __future__ import annotations

import asyncio
import hashlib
import json
import shutil
import urllib.request
import zipfile
from collections.abc import Callable, Sequence
from dataclasses import asdict, dataclass
from pathlib import Path, PurePosixPath
from typing import Protocol

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.config import Settings
from iptv_api.dependencies import session_factory
from iptv_api.models import VodEpisode, VodTitle
from iptv_api.services.vod_media import VOD_MAX_BYTES, StoredVodMedia, VodStorage


DOWNLOAD_MAX_BYTES = VOD_MAX_BYTES + 512 * 1024 * 1024


@dataclass(frozen=True)
class DemoAsset:
    category: str
    title: str
    download_url: str
    project_url: str
    license: str
    attribution: str
    introduction: str
    sort_order: int


DEMO_ASSETS = (
    DemoAsset(
        "movie",
        "Big Buck Bunny",
        "https://download.blender.org/peach/bigbuckbunny_movies/BigBuckBunny_320x180.mp4.zip",
        "https://studio.blender.org/films/big-buck-bunny/",
        "Creative Commons Attribution 3.0",
        "(c) copyright 2008, Blender Foundation / www.bigbuckbunny.org",
        "Blender 基金会开放电影项目 Big Buck Bunny。",
        10,
    ),
    DemoAsset(
        "tv_series",
        "Caminandes: Gran Dillama",
        "https://download.blender.org/demo/movies/caminandes_gran_dillama.mp4.zip",
        "https://studio.blender.org/films/caminandes-3-llamigos/",
        "Creative Commons Attribution 3.0",
        "Blender Foundation | Caminandes open movie project",
        "Caminandes 开放动画系列演示内容。",
        20,
    ),
    DemoAsset(
        "variety",
        "Elephants Dream Teaser",
        "https://download.blender.org/demo/movies/elephantsdream_teaser.mp4.zip",
        "https://studio.blender.org/films/elephants-dream/",
        "Creative Commons Attribution 2.5",
        "(c) copyright 2006, Blender Foundation / Netherlands Media Art Institute",
        "Elephants Dream 开放电影预告片。",
        30,
    ),
    DemoAsset(
        "animation",
        "Sintel Trailer",
        "https://download.blender.org/durian/trailer/sintel_trailer-720p.mp4",
        "https://studio.blender.org/films/sintel/",
        "Creative Commons Attribution 3.0",
        "(c) copyright Blender Foundation | durian.blender.org",
        "Sintel 开放动画电影预告片。",
        40,
    ),
    DemoAsset(
        "short_drama",
        "Tears of Steel Teaser",
        "https://download.blender.org/demo/movies/tears-of-steel_teaser.mp4.zip",
        "https://studio.blender.org/films/tears-of-steel/",
        "Creative Commons Attribution 3.0",
        "(c) copyright Blender Foundation | mango.blender.org",
        "Tears of Steel 开放短片预告片。",
        50,
    ),
)


@dataclass(frozen=True)
class MaterializedAsset:
    path: Path
    original_sha256: str
    original_filename: str


@dataclass(frozen=True)
class SeedResult:
    category: str
    title: str
    status: str
    title_id: str
    episode_id: str | None
    source_url: str
    original_sha256: str | None = None
    stored_sha256: str | None = None
    storage_key: str | None = None
    size_bytes: int | None = None
    duration_ms: int | None = None
    width: int | None = None
    height: int | None = None
    video_codec: str | None = None
    audio_codec: str | None = None


class VodStorageProtocol(Protocol):
    def store(self, source, original_filename: str, content_type: str) -> StoredVodMedia: ...
    def delete(self, storage_key: str) -> None: ...


def download_file(url: str, destination: Path, *, max_bytes: int = DOWNLOAD_MAX_BYTES) -> str:
    destination.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    size = 0
    request = urllib.request.Request(url, headers={"User-Agent": "hotel-iptv-demo-seed/1.0"})
    try:
        with urllib.request.urlopen(request, timeout=120) as response, destination.open("wb") as output:
            declared = response.headers.get("Content-Length")
            if declared is not None and int(declared) > max_bytes:
                raise ValueError("演示视频下载超过大小限制")
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                size += len(chunk)
                if size > max_bytes:
                    raise ValueError("演示视频下载超过大小限制")
                output.write(chunk)
                digest.update(chunk)
    except Exception:
        destination.unlink(missing_ok=True)
        raise
    if size == 0:
        destination.unlink(missing_ok=True)
        raise ValueError("演示视频下载为空")
    return digest.hexdigest()


def extract_single_mp4(archive: Path, destination: Path) -> Path:
    destination.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive) as value:
        files = [item for item in value.infolist() if not item.is_dir()]
        for item in files:
            path = PurePosixPath(item.filename.replace("\\", "/"))
            if path.is_absolute() or ".." in path.parts:
                raise ValueError("ZIP 包含不安全路径")
        videos = [item for item in files if PurePosixPath(item.filename).suffix.lower() == ".mp4"]
        if len(videos) != 1:
            raise ValueError("ZIP 必须且只能包含一个 MP4 文件")
        output = destination / PurePosixPath(videos[0].filename).name
        with value.open(videos[0]) as source, output.open("wb") as target:
            shutil.copyfileobj(source, target, length=1024 * 1024)
        return output


def materialize_demo_asset(asset: DemoAsset, temporary_dir: Path) -> MaterializedAsset:
    suffix = ".zip" if asset.download_url.lower().endswith(".zip") else ".mp4"
    download = temporary_dir / f"{asset.category}{suffix}"
    digest = download_file(asset.download_url, download)
    if suffix == ".zip":
        media = extract_single_mp4(download, temporary_dir / f"{asset.category}-extracted")
    else:
        media = download
    return MaterializedAsset(media, digest, media.name)


async def seed_demo_assets(
    session: AsyncSession,
    vod_dir: Path,
    *,
    assets: Sequence[DemoAsset] = DEMO_ASSETS,
    materialize: Callable[[DemoAsset, Path], MaterializedAsset] = materialize_demo_asset,
    storage: VodStorageProtocol | None = None,
) -> list[SeedResult]:
    temporary_dir = vod_dir / "tmp" / "demo-seed"
    temporary_dir.mkdir(parents=True, exist_ok=True)
    media_storage = storage or VodStorage(vod_dir)
    results: list[SeedResult] = []
    for asset in assets:
        existing = await session.scalar(
            select(VodTitle).where(
                VodTitle.category == asset.category,
                VodTitle.title == asset.title,
            )
        )
        if existing is not None:
            episode = await session.scalar(
                select(VodEpisode).where(VodEpisode.title_id == existing.id).limit(1)
            )
            if episode is not None:
                results.append(
                    SeedResult(
                        asset.category,
                        asset.title,
                        "skipped",
                        str(existing.id),
                        str(episode.id),
                        asset.download_url,
                        storage_key=episode.storage_key,
                    )
                )
                continue

        stored: StoredVodMedia | None = None
        try:
            source = await asyncio.to_thread(materialize, asset, temporary_dir)
            with source.path.open("rb") as stream:
                stored = await asyncio.to_thread(
                    media_storage.store,
                    stream,
                    source.original_filename,
                    "video/mp4",
                )
            title = existing or VodTitle(
                title=asset.title,
                category=asset.category,
                cover_asset_id=None,
                introduction=asset.introduction,
                sort_order=asset.sort_order,
                enabled=True,
            )
            if existing is None:
                session.add(title)
                await session.flush()
            else:
                title.introduction = asset.introduction
                title.sort_order = asset.sort_order
                title.enabled = True
            episode = VodEpisode(
                title_id=title.id,
                episode_number=1,
                name="正片",
                storage_key=stored.storage_key,
                original_filename=source.original_filename,
                content_type="video/mp4",
                size_bytes=stored.size_bytes,
                duration_ms=stored.info.duration_ms,
                width=stored.info.width,
                height=stored.info.height,
                video_codec=stored.info.video_codec,
                audio_codec=stored.info.audio_codec,
                sort_order=1,
                enabled=True,
            )
            session.add(episode)
            await session.commit()
            await session.refresh(title)
            await session.refresh(episode)
            stored_path = vod_dir / "media" / stored.storage_key
            stored_digest = (
                hashlib.sha256(stored_path.read_bytes()).hexdigest()
                if stored_path.is_file()
                else None
            )
            results.append(
                SeedResult(
                    asset.category,
                    asset.title,
                    "created",
                    str(title.id),
                    str(episode.id),
                    asset.download_url,
                    source.original_sha256,
                    stored_digest,
                    stored.storage_key,
                    stored.size_bytes,
                    stored.info.duration_ms,
                    stored.info.width,
                    stored.info.height,
                    stored.info.video_codec,
                    stored.info.audio_codec,
                )
            )
        except Exception:
            await session.rollback()
            if stored is not None:
                await asyncio.to_thread(media_storage.delete, stored.storage_key)
            raise
    return results


async def run() -> None:
    settings = Settings()
    async with session_factory() as session:
        results = await seed_demo_assets(session, settings.vod_dir)
    receipt = {
        "assets": [asdict(asset) for asset in DEMO_ASSETS],
        "results": [asdict(result) for result in results],
    }
    receipt_path = settings.vod_dir / "demo-seed-receipt.json"
    receipt_path.write_text(json.dumps(receipt, ensure_ascii=False, indent=2), encoding="utf-8")
    for result in results:
        print(f"{result.status}: {result.category} / {result.title}")


if __name__ == "__main__":
    asyncio.run(run())
