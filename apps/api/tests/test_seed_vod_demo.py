import hashlib
import threading
import zipfile
from http.server import BaseHTTPRequestHandler, SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from uuid import NAMESPACE_URL, uuid5

import pytest
from sqlalchemy import delete, func, select

from iptv_api.models import VodEpisode, VodTitle
from iptv_api.seed_vod_demo import (
    DEMO_ASSETS,
    MaterializedAsset,
    download_file,
    extract_single_mp4,
    seed_demo_assets,
)
from iptv_api.services.vod_media import StoredVodMedia, VodMediaInfo


def test_demo_manifest_has_exactly_one_title_in_each_supported_category() -> None:
    assert [item.category for item in DEMO_ASSETS] == [
        "movie", "tv_series", "variety", "animation", "short_drama"
    ]
    assert len({item.title for item in DEMO_ASSETS}) == 5
    assert all(item.download_url.startswith("https://download.blender.org/") for item in DEMO_ASSETS)


def test_download_and_safe_single_mp4_extraction(tmp_path: Path) -> None:
    source = tmp_path / "server"
    source.mkdir()
    payload = b"small-mp4-fixture"
    (source / "video.mp4").write_bytes(payload)

    class Handler(SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(source), **kwargs)

        def log_message(self, _format, *args):
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        target = tmp_path / "download.mp4"
        digest = download_file(
            f"http://127.0.0.1:{server.server_port}/video.mp4", target, max_bytes=1024
        )
    finally:
        server.shutdown()
        thread.join()
    assert target.read_bytes() == payload
    assert digest == hashlib.sha256(payload).hexdigest()

    archive = tmp_path / "video.zip"
    with zipfile.ZipFile(archive, "w") as value:
        value.writestr("movie/video.mp4", payload)
    extracted = extract_single_mp4(archive, tmp_path / "extract")
    assert extracted.read_bytes() == payload

    unsafe = tmp_path / "unsafe.zip"
    with zipfile.ZipFile(unsafe, "w") as value:
        value.writestr("../video.mp4", payload)
    with pytest.raises(ValueError, match="路径"):
        extract_single_mp4(unsafe, tmp_path / "unsafe-extract")


def test_download_resumes_after_a_truncated_response(tmp_path: Path) -> None:
    payload = b"0123456789" * 100
    requests: list[str | None] = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            range_header = self.headers.get("Range")
            requests.append(range_header)
            if range_header is None:
                self.send_response(200)
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload[:400])
                self.close_connection = True
                return
            assert range_header == "bytes=400-"
            remaining = payload[400:]
            self.send_response(206)
            self.send_header("Content-Length", str(len(remaining)))
            self.send_header("Content-Range", f"bytes 400-{len(payload) - 1}/{len(payload)}")
            self.end_headers()
            self.wfile.write(remaining)

        def log_message(self, _format, *args):
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        target = tmp_path / "resumed.mp4"
        digest = download_file(
            f"http://127.0.0.1:{server.server_port}/video.mp4", target, max_bytes=2048
        )
    finally:
        server.shutdown()
        thread.join()

    assert requests == [None, "bytes=400-"]
    assert target.read_bytes() == payload
    assert digest == hashlib.sha256(payload).hexdigest()


@pytest.mark.asyncio
async def test_seed_is_idempotent_and_keeps_exact_category_mapping(
    db_session, tmp_path: Path
) -> None:
    materialized_calls = 0

    def materialize(asset, _temporary_dir):
        nonlocal materialized_calls
        materialized_calls += 1
        path = tmp_path / f"{asset.category}.mp4"
        path.write_bytes(asset.category.encode())
        return MaterializedAsset(path, hashlib.sha256(path.read_bytes()).hexdigest(), path.name)

    class Storage:
        def store(self, source, original_filename, content_type):
            data = source.read()
            return StoredVodMedia(
                storage_key=f"{uuid5(NAMESPACE_URL, data.decode())}.mp4",
                size_bytes=len(data),
                info=VodMediaInfo(60_000, 1280, 720, "h264", "aac"),
            )

        def delete(self, _storage_key):
            return None

    demo_titles = [item.title for item in DEMO_ASSETS]
    await db_session.execute(delete(VodTitle).where(VodTitle.title.in_(demo_titles)))
    await db_session.commit()
    try:
        await seed_demo_assets(
            db_session,
            tmp_path,
            assets=DEMO_ASSETS,
            materialize=materialize,
            storage=Storage(),
        )
        await seed_demo_assets(
            db_session,
            tmp_path,
            assets=DEMO_ASSETS,
            materialize=materialize,
            storage=Storage(),
        )

        assert await db_session.scalar(
            select(func.count(VodTitle.id)).where(VodTitle.title.in_(demo_titles))
        ) == 5
        assert await db_session.scalar(
            select(func.count(VodEpisode.id))
            .join(VodTitle)
            .where(VodTitle.title.in_(demo_titles))
        ) == 5
        categories = (
            await db_session.scalars(
                select(VodTitle.category)
                .where(VodTitle.title.in_(demo_titles))
                .order_by(VodTitle.sort_order)
            )
        ).all()
        assert categories == ["movie", "tv_series", "variety", "animation", "short_drama"]
        assert materialized_calls == 5
    finally:
        await db_session.execute(delete(VodTitle).where(VodTitle.title.in_(demo_titles)))
        await db_session.commit()
