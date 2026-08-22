# Local Video-on-Demand Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver locally stored and locally streamed VOD management with five playable demonstration titles in the admin web, modern Android TV client, and Android 4.4 compatibility client.

**Architecture:** PostgreSQL stores draft title and episode metadata while accepted MP4 files live in a dedicated Docker volume. The API streams and validates uploads with FFprobe, unified publication snapshots the enabled catalog, and Nginx serves opaque media paths with HTTP Range support directly to both ExoPlayer clients.

**Tech Stack:** FastAPI, SQLAlchemy 2, Alembic, PostgreSQL 16, FFprobe/FFmpeg, Nginx, Vue 3, Element Plus, Pinia, Vitest, Kotlin/Compose/Media3, Java/Android Views/ExoPlayer 2.18.7, Docker Compose.

**Spec:** `docs/superpowers/specs/2026-08-22-local-vod-design.md`

## Global Constraints

- Categories are exactly `movie`, `tv_series`, `variety`, `animation`, and `short_drama`.
- Each uploaded episode is at most `4 * 1024 * 1024 * 1024` bytes.
- Accepted files are MP4 with H.264 video and at least one AAC audio stream; this release performs no codec transcoding.
- Terminals receive VOD changes only after the existing unified publication succeeds.
- Playback bytes come from local Nginx under `/vod-media/`; the Python API does not proxy video playback.
- Modern Android remains `minSdk 28`; the compatibility application remains `minSdk 19`, Java 8, ExoPlayer `2.18.7`, and v1/v2 signed.
- UI copy remains Simplified Chinese and all TV screens remain landscape and DPAD operable.
- Existing hotel, channel, announcement, publication, and live playback contracts must remain backward compatible.
- Preserve the existing uncommitted line-ending state of `apps/android-tv/app/build.gradle.kts` and do not stage `artifacts/` wholesale.

---

### Task 1: Add VOD Persistence and Database Constraints

**Files:**
- Modify: `apps/api/src/iptv_api/models.py`
- Create: `apps/api/alembic/versions/0009_local_vod.py`
- Create: `apps/api/tests/test_vod_models.py`

**Interfaces:**
- Produces: `VodTitle` and `VodEpisode` SQLAlchemy models.
- Produces: category, positive episode number, unique `(title_id, episode_number)`, and storage-key database constraints used by all later API tasks.

- [ ] **Step 1: Write failing persistence tests**

Add tests that insert all five categories, reject an unknown category, reject episode number zero, reject duplicate episode numbers within one title, and allow episode number one under two different titles.

```python
@pytest.mark.asyncio
async def test_episode_number_is_unique_within_title(db_session):
    title = VodTitle(title="示例电影", category="movie", introduction="", enabled=True)
    db_session.add(title)
    await db_session.flush()
    db_session.add_all([
        VodEpisode(
            title_id=title.id, episode_number=1, name="正片", storage_key="a.mp4",
            original_filename="a.mp4", content_type="video/mp4", size_bytes=1024,
            duration_ms=60_000, width=1280, height=720, video_codec="h264",
            audio_codec="aac", sort_order=1, enabled=True,
        ),
        VodEpisode(
            title_id=title.id, episode_number=1, name="重复", storage_key="b.mp4",
            original_filename="b.mp4", content_type="video/mp4", size_bytes=1024,
            duration_ms=60_000, width=1280, height=720, video_codec="h264",
            audio_codec="aac", sort_order=2, enabled=True,
        ),
    ])
    with pytest.raises(IntegrityError):
        await db_session.commit()
```

- [ ] **Step 2: Run the model tests and verify they fail**

Run from `apps/api` with the repository test database configured:

```powershell
$env:DATABASE_URL='postgresql+asyncpg://iptv:iptv-local-password@localhost:5432/iptv_test'
pytest tests/test_vod_models.py -q
```

Expected: collection or import failure because `VodTitle` and `VodEpisode` do not exist.

- [ ] **Step 3: Add the models and migration**

Implement the stable fields from the spec. Use `BigInteger` for `size_bytes` and `duration_ms`, UUID foreign keys, and explicit checks:

```python
class VodTitle(Timestamped, Base):
    __tablename__ = "vod_titles"
    __table_args__ = (
        CheckConstraint(
            "category IN ('movie','tv_series','variety','animation','short_drama')",
            name="ck_vod_titles_category",
        ),
    )
    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    title: Mapped[str] = mapped_column(String(255), nullable=False)
    category: Mapped[str] = mapped_column(String(32), nullable=False)
    cover_asset_id: Mapped[UUID | None] = mapped_column(ForeignKey("assets.id"))
    introduction: Mapped[str] = mapped_column(Text, default="", nullable=False)
    sort_order: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
```

`VodEpisode` must include `title_id`, `episode_number`, `name`, `storage_key`, `original_filename`, `content_type`, `size_bytes`, `duration_ms`, `width`, `height`, `video_codec`, `audio_codec`, `sort_order`, and `enabled`. The foreign key uses `ondelete="CASCADE"`; the API deletion guard in Task 3 prevents unsafe cascades.

- [ ] **Step 4: Apply the migration to the test database and rerun tests**

```powershell
alembic upgrade head
pytest tests/test_vod_models.py -q
```

Expected: all VOD model tests pass.

- [ ] **Step 5: Commit the persistence layer**

```powershell
git add apps/api/src/iptv_api/models.py apps/api/alembic/versions/0009_local_vod.py apps/api/tests/test_vod_models.py
git commit -m "后端：新增点播资源数据模型"
```

### Task 2: Implement Bounded MP4 Ingestion and FFprobe Validation

**Files:**
- Modify: `apps/api/src/iptv_api/config.py`
- Create: `apps/api/src/iptv_api/services/vod_media.py`
- Create: `apps/api/tests/test_vod_media.py`

**Interfaces:**
- Produces: `VodMediaInfo`, `StoredVodMedia`, `VodMediaError`, and `store_vod_upload(source, original_filename, content_type, vod_dir) -> StoredVodMedia`.
- Produces: `safe_vod_media_path(vod_dir, storage_key) -> Path` and `delete_vod_media(vod_dir, storage_key) -> None`.
- Consumes: a seekable binary upload stream; callers execute the synchronous service through `run_in_threadpool`.

- [ ] **Step 1: Write failing unit tests for ingestion**

Use a fake probe runner and in-memory binary streams to verify chunked copying, the exact 4 GiB boundary via a small injected limit, extension/MIME rejection, H.264/AAC acceptance, incompatible codec rejection, timeout cleanup, UUID `.mp4` storage keys, and traversal rejection.

```python
def test_store_rejects_incompatible_audio_and_removes_temp(tmp_path):
    runner = FakeProbeRunner(video_codec="h264", audio_codec="mp3")
    with pytest.raises(VodMediaError, match="AAC"):
        store_vod_upload(
            BytesIO(b"media"), "bad.mp4", "video/mp4", tmp_path,
            runner=runner, max_bytes=1024,
        )
    assert list((tmp_path / "tmp").glob("*")) == []
    assert list((tmp_path / "media").glob("*")) == []
```

- [ ] **Step 2: Run the service tests and verify they fail**

```powershell
pytest tests/test_vod_media.py -q
```

Expected: import failure for `iptv_api.services.vod_media`.

- [ ] **Step 3: Implement the media service**

Add these exact service constants and immutable results:

```python
VOD_UPLOAD_CHUNK_BYTES = 1024 * 1024
VOD_MAX_BYTES = 4 * 1024 * 1024 * 1024
VOD_PROBE_TIMEOUT_SECONDS = 30

@dataclass(frozen=True)
class VodMediaInfo:
    duration_ms: int
    width: int
    height: int
    video_codec: str
    audio_codec: str

@dataclass(frozen=True)
class StoredVodMedia:
    storage_key: str
    size_bytes: int
    info: VodMediaInfo
```

Copy in 1 MiB chunks while incrementing `size_bytes`; fail immediately after the limit is exceeded. Invoke FFprobe with a fixed argument array and parse JSON:

```python
[
    "ffprobe", "-v", "error", "-print_format", "json",
    "-show_format", "-show_streams", str(temp_path),
]
```

Require a format name containing `mp4`, one H.264 video stream with positive dimensions, one AAC audio stream, and positive duration. Move the temporary file with `Path.replace()` only after validation. Every failure path unlinks the temporary file.

- [ ] **Step 4: Add settings and rerun tests**

Add `vod_dir: Path = Path("/data/vod")` to `Settings`, then run:

```powershell
pytest tests/test_vod_media.py -q
```

Expected: all ingestion and cleanup tests pass.

- [ ] **Step 5: Commit the ingestion service**

```powershell
git add apps/api/src/iptv_api/config.py apps/api/src/iptv_api/services/vod_media.py apps/api/tests/test_vod_media.py
git commit -m "后端：实现点播文件校验与本地存储"
```

### Task 3: Add Authenticated VOD Administration APIs

**Files:**
- Create: `apps/api/src/iptv_api/routes/admin_vod.py`
- Modify: `apps/api/src/iptv_api/main.py`
- Modify: `apps/api/tests/conftest.py`
- Create: `apps/api/tests/test_vod_admin.py`

**Interfaces:**
- Produces title endpoints under `/api/v1/admin/draft/vod/titles`.
- Produces episode upload at `POST /api/v1/admin/draft/vod/titles/{title_id}/episodes` using multipart fields `episode_number`, `name`, `sort_order`, `enabled`, and `file`.
- Produces episode update/delete under `/api/v1/admin/draft/vod/episodes/{episode_id}` and storage usage at `/api/v1/admin/draft/vod/storage`.
- Returns nested snake_case title responses with `created_at`, `updated_at`, `episodes`, and each episode's `/vod-media/{storage_key}` `media_url`.

- [ ] **Step 1: Write failing API tests**

Cover authentication/CSRF, category validation, missing cover asset, CRUD ordering, upload success with the media service dependency overridden, duplicate episode number conflict, 4 GB error mapping, storage totals, and deleting unreferenced files.

Add current-publication deletion tests using this payload shape:

```python
version = PublishedVersion(
    public_payload={"vod": [{"id": str(title.id), "episodes": [{"id": str(episode.id)}]}]},
    private_source_payload_encrypted={"channels": []},
)
```

Assert title and episode deletion return `409` while referenced.

- [ ] **Step 2: Run the API tests and verify they fail**

```powershell
pytest tests/test_vod_admin.py -q
```

Expected: routes return `404`.

- [ ] **Step 3: Implement strict request and response models**

Use `extra="forbid"`, trimmed nonblank names, the fixed category literal, non-negative sort order, and positive episode numbers. Add a route-local dependency so tests can replace storage behavior:

```python
def get_vod_storage() -> VodStorage:
    return VodStorage(Settings().vod_dir)
```

The production implementation calls `store_vod_upload` in `run_in_threadpool`. On a database conflict or commit failure after finalization, delete the newly stored file before returning.

- [ ] **Step 4: Implement CRUD and deletion guards**

Load titles ordered by `sort_order, created_at, id` and episodes by `sort_order, episode_number, id`. Validate cover assets against `Asset`. Before delete, inspect only the current `PublishedVersion.public_payload["vod"]`; return `409` with `请先停用资源并统一发布后再删除` when referenced.

Delete an unreferenced episode row and file as one guarded operation. Deleting an unreferenced title collects its episode storage keys, commits the cascade, then removes those files. Missing files are logged but do not resurrect deleted database records.

- [ ] **Step 5: Register the router and stabilize fixture cleanup**

Include `admin_vod.router` in `main.py`. Extend database test cleanup to remove test VOD rows before assets so cover foreign keys do not break existing fixtures.

- [ ] **Step 6: Run focused and regression API tests**

```powershell
pytest tests/test_vod_admin.py tests/test_drafts.py tests/test_auth.py -q
```

Expected: all selected tests pass.

- [ ] **Step 7: Commit the admin API**

```powershell
git add apps/api/src/iptv_api/routes/admin_vod.py apps/api/src/iptv_api/main.py apps/api/tests/conftest.py apps/api/tests/test_vod_admin.py
git commit -m "后端：提供点播资源管理接口"
```

### Task 4: Extend Unified Publication and Terminal Projection

**Files:**
- Modify: `apps/api/src/iptv_api/schemas.py`
- Modify: `apps/api/src/iptv_api/services/publish.py`
- Modify: `apps/api/src/iptv_api/routes/admin_publish.py`
- Modify: `apps/api/src/iptv_api/services/terminal_config.py`
- Modify: `apps/api/tests/test_publish.py`
- Modify: `apps/api/tests/test_terminals.py`

**Interfaces:**
- Consumes: enabled `VodTitle` and `VodEpisode` rows and `Settings.vod_dir`.
- Produces: immutable `public_payload["vod"]` records and terminal `vod` records with `cover_url` and absolute local `media_url` values.
- Produces: `validate_vod_files(payload, vod_dir) -> None` called before a candidate publication activates.

- [ ] **Step 1: Write failing snapshot and terminal-contract tests**

Verify disabled titles/episodes are excluded, enabled titles without enabled episodes reject publication, missing files reject publication, sort order is deterministic, covers are projected through terminal asset URLs, and media URLs use the request authority:

```python
assert config["vod"][0]["episodes"][0]["media_url"] == (
    "http://hotel.test/vod-media/episode-key.mp4"
)
```

Also verify an old published payload without `vod` projects `vod: []` so existing cached and test snapshots remain valid.

- [ ] **Step 2: Run focused publication tests and verify they fail**

```powershell
pytest tests/test_publish.py tests/test_terminals.py -q
```

Expected: VOD assertions fail because snapshots and terminal projection omit the catalog.

- [ ] **Step 3: Add VOD snapshot serialization**

Extend `build_published_snapshot()` with enabled titles and enabled episodes. Snapshot episode fields are stable metadata plus `storage_key`; never serialize filesystem paths or original client paths.

```python
"vod": [{
    "id": str(title.id),
    "title": title.title,
    "category": title.category,
    "cover_asset_id": _uuid_text(title.cover_asset_id),
    "introduction": title.introduction,
    "sort_order": title.sort_order,
    "episodes": [
        {
            "id": str(episode.id),
            "episode_number": episode.episode_number,
            "name": episode.name,
            "storage_key": episode.storage_key,
            "duration_ms": episode.duration_ms,
            "width": episode.width,
            "height": episode.height,
            "video_codec": episode.video_codec,
            "audio_codec": episode.audio_codec,
            "sort_order": episode.sort_order,
        }
        for episode in episodes_by_title.get(title.id, [])
    ],
}]
```

- [ ] **Step 4: Add publication preflight**

Pass `Settings().vod_dir` into `PublishService` from `admin_publish.py`. Before persisting the candidate pointer, validate that every storage key resolves below `vod_dir/media` and exists as a regular file. Raise `PublishError` with the title/episode name when a file is missing.

- [ ] **Step 5: Project terminal URLs**

Extend `_asset_ids()` to include VOD cover IDs and add `_project_vod_title()`. Build media URLs with quoted opaque storage keys:

```python
f"{api_base_url.rstrip('/')}/vod-media/{quote(storage_key, safe='')}"
```

Reject invalid storage keys through `safe_vod_media_path` semantics before URL generation.

- [ ] **Step 6: Run publication, terminal, and websocket regressions**

```powershell
pytest tests/test_publish.py tests/test_terminals.py tests/test_ws_hub.py -q
```

Expected: all selected tests pass and push publication remains version-only.

- [ ] **Step 7: Commit publication support**

```powershell
git add apps/api/src/iptv_api/schemas.py apps/api/src/iptv_api/services/publish.py apps/api/src/iptv_api/routes/admin_publish.py apps/api/src/iptv_api/services/terminal_config.py apps/api/tests/test_publish.py apps/api/tests/test_terminals.py
git commit -m "后端：将点播目录接入统一发布"
```

### Task 5: Serve Local Media Through Docker and Nginx Range Requests

**Files:**
- Modify: `compose.yaml`
- Modify: `.env.example`
- Modify: `infra/nginx/default.conf`
- Modify: `apps/api/tests/test_nginx.py`

**Interfaces:**
- Produces: persistent `vod_data` volume mounted read-write at `/data/vod` in API and read-only in Nginx.
- Produces: unauthenticated LAN playback endpoint `/vod-media/{uuid}.mp4` with byte ranges and no directory listing.
- Produces: streamed admin upload proxy behavior while the API remains the 4 GiB authority.

- [ ] **Step 1: Write failing infrastructure contract tests**

Extend `test_nginx.py` to assert the VOD alias, `autoindex off`, upload request buffering disablement, and an upload body limit above 4 GiB. Add a compose text/YAML assertion that API and Nginx mount the same named volume with Nginx read-only.

```python
assert "location /vod-media/" in text
assert "alias /data/vod/media/;" in text
assert "proxy_request_buffering off;" in text
```

- [ ] **Step 2: Run the infrastructure tests and verify they fail**

```powershell
pytest tests/test_nginx.py -q
```

Expected: missing VOD location and volume assertions fail.

- [ ] **Step 3: Add volume and environment wiring**

Set `VOD_DIR=/data/vod`, mount `vod_data:/data/vod` on API, mount `vod_data:/data/vod:ro` on Nginx, and declare `vod_data` under top-level volumes. The existing API Dockerfile already installs FFmpeg/FFprobe and needs no package change.

- [ ] **Step 4: Add Nginx upload and media locations**

Use a specific upload proxy location before `/api/`:

```nginx
location /api/v1/admin/draft/vod/ {
    client_max_body_size 5g;
    proxy_request_buffering off;
    proxy_read_timeout 3600s;
    proxy_send_timeout 3600s;
    proxy_pass http://api:8000;
    proxy_http_version 1.1;
    proxy_set_header Host $http_host;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $connection_upgrade;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
}

location /vod-media/ {
    alias /data/vod/media/;
    autoindex off;
    add_header Accept-Ranges bytes always;
}
```

Nginx's static module supplies `206 Partial Content`; do not add application-side range parsing.

- [ ] **Step 5: Verify config syntax and a real byte-range response**

```powershell
pytest tests/test_nginx.py -q
docker compose config --quiet
docker compose up -d --build api nginx
docker compose exec nginx nginx -t
```

After placing a test MP4 through the API, assign its returned key and run:

```powershell
$storageKey = '00000000-0000-4000-8000-000000000001.mp4'
curl.exe -i -H "Range: bytes=0-1023" "http://127.0.0.1:8080/vod-media/$storageKey"
```

Replace the sample UUID value with the exact `storage_key` returned by that upload. Expect status `206`, `Content-Range`, and exactly 1024 response bytes.

- [ ] **Step 6: Commit local delivery infrastructure**

```powershell
git add compose.yaml .env.example infra/nginx/default.conf apps/api/tests/test_nginx.py
git commit -m "部署：通过 Nginx 分发本地点播文件"
```

### Task 6: Add Admin Web VOD Contracts, API Client, and Draft State

**Files:**
- Modify: `apps/admin-web/src/types/contracts.ts`
- Modify: `apps/admin-web/src/api/admin.ts`
- Modify: `apps/admin-web/src/api/admin.spec.ts`
- Modify: `apps/admin-web/src/stores/draft.ts`
- Modify: `apps/admin-web/src/stores/draft.spec.ts`

**Interfaces:**
- Produces: `VodCategory`, `VodTitleDraft`, `VodEpisodeDraft`, `VodStorageUsage`, create/patch types, and `DraftSection` value `vod`.
- Produces: `adminApi` VOD CRUD, upload-progress callback, and storage methods.
- Produces: Pinia `vodTitles`, mutations, and `markSaved('vod')` behavior.

- [ ] **Step 1: Write failing API mapping tests**

Mock snake_case API responses and assert camelCase mapping for nested episodes, codecs, duration, size, and media URL. Test multipart field names and progress forwarding:

```typescript
await adminApi.uploadVodEpisode('title-1', file, {
  episodeNumber: 2,
  name: '第二集',
  sortOrder: 20,
  enabled: true,
}, onProgress)
expect(postedForm.get('episode_number')).toBe('2')
```

- [ ] **Step 2: Write failing draft-store tests**

Assert VOD loads with the other draft sections, title/episode mutations mark only `vod` dirty, and `markPublished()` clears the marker without discarding rows.

- [ ] **Step 3: Run frontend tests and verify they fail**

```powershell
cd apps/admin-web
pnpm test -- src/api/admin.spec.ts src/stores/draft.spec.ts
```

Expected: missing VOD types and methods fail compilation.

- [ ] **Step 4: Add exact TypeScript contracts**

```typescript
export type VodCategory = 'movie' | 'tv_series' | 'variety' | 'animation' | 'short_drama'
export interface VodEpisodeDraft {
  id: string; titleId: string; episodeNumber: number; name: string
  mediaUrl: string; originalFilename: string; sizeBytes: number
  durationMs: number; width: number; height: number
  videoCodec: 'h264'; audioCodec: 'aac'; sortOrder: number; enabled: boolean
  createdAt: string; updatedAt: string
}
export interface VodTitleDraft {
  id: string; title: string; category: VodCategory; coverAssetId: string | null
  introduction: string; sortOrder: number; enabled: boolean
  episodes: VodEpisodeDraft[]; createdAt: string; updatedAt: string
}
```

Extend `DraftSnapshot` and published payload contracts with VOD.

- [ ] **Step 5: Implement API and store methods**

Use Axios `onUploadProgress` to report `Math.round(loaded * 100 / total)` only when `total` is known. Add store methods `createVodTitle`, `saveVodTitle`, `deleteVodTitle`, `uploadVodEpisode`, `saveVodEpisode`, and `deleteVodEpisode`; each updates the nested in-memory row returned by the server and marks `vod` saved-dirty.

- [ ] **Step 6: Run tests and typecheck**

```powershell
pnpm test -- src/api/admin.spec.ts src/stores/draft.spec.ts
pnpm typecheck
```

Expected: focused tests and TypeScript checking pass.

- [ ] **Step 7: Commit admin data integration**

```powershell
git add apps/admin-web/src/types/contracts.ts apps/admin-web/src/api/admin.ts apps/admin-web/src/api/admin.spec.ts apps/admin-web/src/stores/draft.ts apps/admin-web/src/stores/draft.spec.ts
git commit -m "管理端：接入点播资源数据接口"
```

### Task 7: Build the Admin VOD Management Experience

**Files:**
- Create: `apps/admin-web/src/views/VodView.vue`
- Create: `apps/admin-web/src/views/VodView.spec.ts`
- Create: `apps/admin-web/src/components/VodTitleDialog.vue`
- Create: `apps/admin-web/src/components/VodEpisodeManager.vue`
- Create: `apps/admin-web/src/components/VodPreviewDialog.vue`
- Create: `apps/admin-web/src/components/VodPreviewDialog.spec.ts`
- Modify: `apps/admin-web/src/router/index.ts`
- Modify: `apps/admin-web/src/layouts/AdminLayout.vue`
- Modify: `apps/admin-web/src/styles/index.css`

**Interfaces:**
- Consumes: Task 6 store methods and contracts.
- Produces: `/vod` admin route, `本地资源` side navigation, title filters/table, title editor, one-file episode upload, storage usage, preview, and guarded deletion UX.

- [ ] **Step 1: Write failing component tests**

Mount `VodView` with a testing Pinia and assert category/status/search filtering, exact Chinese category labels, title creation, opening episode management, upload progress, enabled toggles, and rendering server `409` deletion messages.

For preview, verify dialog close pauses, clears `src`, calls `load()`, and reopening binds the current URL. This prevents recurrence of the existing black-screen/retained-audio lifecycle class of bug.

- [ ] **Step 2: Run component tests and verify they fail**

```powershell
pnpm test -- src/views/VodView.spec.ts src/components/VodPreviewDialog.spec.ts
```

Expected: components do not exist.

- [ ] **Step 3: Implement route and navigation**

Register `vod` in `protectedPages` and `pageComponents`. Add an Element Plus film icon and the label `本地资源` between channel and announcement management.

- [ ] **Step 4: Implement the catalog table and editor**

Use a restrained management layout, not nested cards. The table columns are cover, title, category, episode count, total duration, state, update time when available, and operations. Operations are icon buttons with tooltips for edit, episode management, preview, and delete.

The title dialog validates a nonblank title and supports existing image assets for the cover. Category labels are `电影`, `电视剧`, `综艺`, `动漫`, and `短剧`.

- [ ] **Step 5: Implement episode upload and metadata display**

Use `el-upload` with automatic upload disabled so the component submits exactly one file through the store. Accept `.mp4`, display the 4 GB limit before selection, show progress, and render duration, resolution, codec, and file size after success. Disable duplicate submission while uploading.

- [ ] **Step 6: Implement preview cleanup and storage usage**

Use native `<video controls preload="metadata">` with no autoplay. On close run:

```typescript
video.pause()
video.removeAttribute('src')
video.load()
```

Display accepted VOD bytes from the storage endpoint in the page header.

- [ ] **Step 7: Run frontend verification**

```powershell
pnpm test
pnpm build
```

Expected: all Vitest tests, Vue type checking, and Vite build pass.

- [ ] **Step 8: Commit the admin UI**

```powershell
git add apps/admin-web/src/views/VodView.vue apps/admin-web/src/views/VodView.spec.ts apps/admin-web/src/components/VodTitleDialog.vue apps/admin-web/src/components/VodEpisodeManager.vue apps/admin-web/src/components/VodPreviewDialog.vue apps/admin-web/src/components/VodPreviewDialog.spec.ts apps/admin-web/src/router/index.ts apps/admin-web/src/layouts/AdminLayout.vue apps/admin-web/src/styles/index.css
git commit -m "管理端：实现本地点播资源管理页面"
```

### Task 8: Add Modern Android VOD Contract and Resume Storage

**Files:**
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/domain/AppConfig.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/VodResumeStore.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/VodResumePolicy.kt`
- Modify: `apps/android-tv/app/src/test/java/com/example/iptv/data/ConfigRepositoryTest.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/data/VodResumeStoreTest.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/player/VodResumePolicyTest.kt`

**Interfaces:**
- Produces: serializable `VodTitle`, `VodEpisode`, and `PublishedConfig.vod`.
- Produces: `VodResumeStore.positionFor(episodeId)`, `save(episodeId, positionMs)`, `commit(episodeId, positionMs)`, `remove(episodeId)`, and `prune(validEpisodeIds)`.
- Produces: `VodResumePolicy.startPosition(positionMs, durationMs) -> Long`, treating the final 120 seconds as complete.

- [ ] **Step 1: Write failing config and resume tests**

Decode a terminal payload with all five categories and reject duplicate title/episode IDs, non-HTTP media URLs, nonpositive episode numbers, and titles with no episodes. Verify missing `vod` decodes as an empty list.

```kotlin
assertEquals(0L, VodResumePolicy.startPosition(durationMs - 119_000, durationMs))
assertEquals(saved, VodResumePolicy.startPosition(saved, durationMs))
```

- [ ] **Step 2: Run focused unit tests and verify they fail**

```powershell
cd apps/android-tv
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.iptv.data.*" --tests "com.example.iptv.player.VodResumePolicyTest"
```

Expected: VOD types and policy are unresolved.

- [ ] **Step 3: Extend the terminal model and validation**

Use `@SerialName("media_url")`, `duration_ms`, `episode_number`, and other snake_case fields. Validate category membership, uniqueness across the full VOD catalog, HTTP/HTTPS media URLs, and positive durations/dimensions.

- [ ] **Step 4: Implement bounded local resume storage**

Store a JSON object in a dedicated private `SharedPreferences` file named `vod_resume`. Keep at most 200 most recently updated episode entries. `save()` uses `apply()` during periodic updates and `commit()` uses synchronous persistence for activity/route exit; tests use an in-memory preference adapter rather than Android disk.

- [ ] **Step 5: Run modern data tests**

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.iptv.data.*" --tests "com.example.iptv.player.VodResumePolicyTest"
```

Expected: focused tests pass.

- [ ] **Step 6: Commit the modern VOD contract**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/domain/AppConfig.kt apps/android-tv/app/src/main/java/com/example/iptv/data/VodResumeStore.kt apps/android-tv/app/src/main/java/com/example/iptv/player/VodResumePolicy.kt apps/android-tv/app/src/test/java/com/example/iptv/data/ConfigRepositoryTest.kt apps/android-tv/app/src/test/java/com/example/iptv/data/VodResumeStoreTest.kt apps/android-tv/app/src/test/java/com/example/iptv/player/VodResumePolicyTest.kt
git commit -m "安卓端：解析点播目录并保存续播进度"
```

### Task 9: Implement Modern Android Catalog, Details, and Player

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/VodPlayerController.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/player/VodPlayerControllerTest.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/VodCatalogScreen.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/VodDetailScreen.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/VodPlayerScreen.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/ui/VodNavigationTest.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt`

**Interfaces:**
- Consumes: `PublishedConfig.vod` and `VodResumeStore` from Task 8.
- Produces routes `vod`, `vod/{titleId}`, and `vod/{titleId}/{episodeId}/play`.
- Produces `VodPlayerController` commands `togglePlayPause`, `seekBy`, `seekTo`, `previousEpisode`, `nextEpisode`, `selectEpisode`, `retry`, and `release`.

- [ ] **Step 1: Write failing controller tests**

Use a fake `VodPlaybackEngine` and fake resume store. Verify initial resume, 10-second rewind/fast-forward clamping, previous/next selection, automatic next episode on ended, final episode completion, retry, periodic saves, immediate save on episode change, and release.

- [ ] **Step 2: Write failing navigation/presentation tests**

Verify category order and Chinese labels, deterministic title/episode sorting, empty category behavior, movie tile route, play-versus-resume label, and stable route helpers for IDs.

- [ ] **Step 3: Run focused tests and verify they fail**

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.iptv.player.VodPlayerControllerTest" --tests "com.example.iptv.ui.VodNavigationTest"
```

Expected: new controller and screens are missing.

- [ ] **Step 4: Implement the Media3 VOD engine and controller**

Create a separate ExoPlayer with VOD-oriented buffering:

```kotlin
DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 30_000, 1_000, 2_000).build()
```

Use `MediaItem.fromUri(episode.mediaUrl)` with `DefaultHttpDataSource`. Bind one player at a time, seek to normalized resume position after prepare, save every 10 seconds while playing, and immediately persist before replacing or releasing the current episode.

- [ ] **Step 5: Build catalog and detail screens**

Use five category tabs, poster/fallback tiles, explicit DPAD focus, and focus restoration by title ID. The details screen shows cover, introduction, `立即播放` or `继续播放`, and episode buttons. Load cover images with the existing terminal authorization headers.

- [ ] **Step 6: Build the player screen**

Use Media3 `PlayerView` through `AndroidView`, a DPAD-operable overlay, progress bar, elapsed/total time, previous/next buttons, and an episode panel. Back closes the episode panel first, then exits playback after committing progress.

- [ ] **Step 7: Wire navigation and replace the development dialog**

Add `onVod` to `WelcomeScreen`, remove the movie development dialog state, and navigate the movie tile to `Routes.VOD`. Inject one application-scoped `VodResumeStore` through `IptvApplication` into the published navigation tree.

- [ ] **Step 8: Run modern Android verification**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Expected: tests, lint, and debug APK build pass.

- [ ] **Step 9: Commit the modern VOD UI**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/player/VodPlayerController.kt apps/android-tv/app/src/test/java/com/example/iptv/player/VodPlayerControllerTest.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/VodCatalogScreen.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/VodDetailScreen.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/VodPlayerScreen.kt apps/android-tv/app/src/test/java/com/example/iptv/ui/VodNavigationTest.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt
git commit -m "安卓端：实现本地点播浏览与播放"
```

### Task 10: Add Android 4.4 VOD Contract and Resume Storage

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/VodTitle.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/VodEpisode.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/PublishedConfig.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigJsonParser.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/LegacyVodResumeStore.java`
- Modify: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ConfigJsonParserTest.java`
- Create: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/LegacyVodResumeStoreTest.java`

**Interfaces:**
- Produces immutable Java VOD models and `PublishedConfig.getVod()`.
- Produces API 19-safe resume methods matching Task 8 semantics and the same 120-second completion threshold.

- [ ] **Step 1: Write failing parser and resume tests**

Use the same valid/invalid JSON cases as the modern client. Assert old payloads without `vod` remain valid. Verify bounded 200-entry storage, prune, final-two-minute reset, and stable episode-ID keys.

- [ ] **Step 2: Run focused legacy tests and verify they fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.data.ConfigJsonParserTest" --tests "com.example.iptv.legacy.data.LegacyVodResumeStoreTest"
```

Expected: VOD Java types and store do not exist.

- [ ] **Step 3: Implement immutable API 19 models and parser validation**

Use `Collections.unmodifiableList(new ArrayList<>(values))`, `java.net.URI`, and no Java APIs introduced after API 19. Validate fixed categories, unique IDs, positive values, and HTTP/HTTPS media URLs.

- [ ] **Step 4: Implement SharedPreferences resume storage**

Store JSON through platform `org.json`, track `position_ms` and `updated_at`, and expose synchronous `commitPosition` for `Activity.onStop()`. Do not request external-storage permissions.

- [ ] **Step 5: Run legacy data verification**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.data.*"
```

Expected: all legacy data tests pass.

- [ ] **Step 6: Commit the legacy contract**

```powershell
git add apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/VodTitle.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/VodEpisode.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/PublishedConfig.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigJsonParser.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/LegacyVodResumeStore.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ConfigJsonParserTest.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/LegacyVodResumeStoreTest.java
git commit -m "兼容版：解析点播目录并保存续播进度"
```

### Task 11: Implement Android 4.4 Catalog, Details, and Player

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyVodPlayerController.java`
- Create: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/LegacyVodPlayerControllerTest.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/VodCatalogActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/VodDetailActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/VodPlayerActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_vod_catalog.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_vod_detail.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_vod_player.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/item_vod_title.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/item_vod_episode.xml`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HomeActivity.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LegacyIptvApplication.java`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Modify: `apps/android-tv/legacy-app/src/main/res/values/strings.xml`

**Interfaces:**
- Consumes: Task 10 models/store and current `LegacySession` configuration.
- Produces: three landscape-only activities and one VOD ExoPlayer controller independent of live diagnostics/retry policy.

- [ ] **Step 1: Write failing pure controller tests**

Extract player decisions behind a small engine interface. Test 10-second seeking, clamping, episode transitions, automatic next, resume selection, ended final episode, retry, and immediate save before release without requiring Android instrumentation.

- [ ] **Step 2: Run the controller tests and verify they fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.player.LegacyVodPlayerControllerTest"
```

Expected: controller does not exist.

- [ ] **Step 3: Implement the legacy VOD controller**

Create one ExoPlayer instance with `DefaultHttpDataSource.Factory`, `ProgressiveMediaSource.Factory`, and VOD buffer durations `5000, 30000, 1000, 2000`. Handle `STATE_READY`, `STATE_ENDED`, and `PlaybackException`; save position every 10 seconds through the main-thread handler.

- [ ] **Step 4: Implement catalog and details activities**

Use platform Views, fixed category buttons, a scrollable title grid/list, sampled cover loading, and explicit `nextFocus*` attributes where layout order is insufficient. Pass only stable title/episode IDs in intents and resolve objects from `LegacySession`.

- [ ] **Step 5: Implement the player activity**

Use `PlayerView` plus explicit previous, rewind, play/pause, fast-forward, next, and episode-list controls. Map media rewind/fast-forward keys and DPAD controls. Back closes the episode panel first and otherwise commits resume before finishing.

- [ ] **Step 6: Wire the home tile and manifest**

Replace the development `AlertDialog` with navigation to `VodCatalogActivity`. Register all three activities as non-exported landscape activities. Initialize `LegacyVodResumeStore` in `LegacyIptvApplication` and expose a getter.

- [ ] **Step 7: Run legacy verification**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
```

Expected: unit tests, API 19 lint, and v1/v2-compatible debug APK build pass.

- [ ] **Step 8: Commit the legacy VOD UI**

```powershell
git add apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyVodPlayerController.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/LegacyVodPlayerControllerTest.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/VodCatalogActivity.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/VodDetailActivity.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/VodPlayerActivity.java apps/android-tv/legacy-app/src/main/res/layout/activity_vod_catalog.xml apps/android-tv/legacy-app/src/main/res/layout/activity_vod_detail.xml apps/android-tv/legacy-app/src/main/res/layout/activity_vod_player.xml apps/android-tv/legacy-app/src/main/res/layout/item_vod_title.xml apps/android-tv/legacy-app/src/main/res/layout/item_vod_episode.xml apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HomeActivity.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LegacyIptvApplication.java apps/android-tv/legacy-app/src/main/AndroidManifest.xml apps/android-tv/legacy-app/src/main/res/values/strings.xml
git commit -m "兼容版：实现本地点播浏览与播放"
```

### Task 12: Seed Five Licensed Demonstration Titles and Complete End-to-End Verification

**Files:**
- Create: `apps/api/src/iptv_api/seed_vod_demo.py`
- Create: `apps/api/tests/test_seed_vod_demo.py`
- Create: `docs/demo-vod-sources.md`
- Modify: `docs/STARTUP_GUIDE.md`
- Create: `scripts/verify-vod.ps1`

**Interfaces:**
- Produces: idempotent `python -m iptv_api.seed_vod_demo` command that downloads, validates, and inserts enabled draft content without publishing it implicitly.
- Produces: source, license, attribution, original SHA-256, stored SHA-256, codec, dimensions, duration, and local title records.
- Consumes: official Blender download assets and the media service from Task 2.

- [ ] **Step 1: Write failing idempotency and manifest tests**

Use a local HTTP test server and tiny generated H.264/AAC fixtures to verify download, ZIP extraction, validation, exact category mapping, transaction rollback, checksum capture, and a second run that updates/skips the same title instead of duplicating it.

- [ ] **Step 2: Run seed tests and verify they fail**

```powershell
cd apps/api
pytest tests/test_seed_vod_demo.py -q
```

Expected: seed module does not exist.

- [ ] **Step 3: Implement the fixed demonstration manifest**

Use these official Blender-hosted candidates and category assignments:

| Category | Title | Official download |
| --- | --- | --- |
| `movie` | Big Buck Bunny | `https://download.blender.org/peach/bigbuckbunny_movies/BigBuckBunny_320x180.mp4.zip` |
| `tv_series` | Caminandes: Gran Dillama | `https://download.blender.org/demo/movies/caminandes_gran_dillama.mp4.zip` |
| `variety` | Elephants Dream Teaser | `https://download.blender.org/demo/movies/elephantsdream_teaser.mp4.zip` |
| `animation` | Sintel Trailer | `https://download.blender.org/durian/trailer/sintel_trailer-720p.mp4` |
| `short_drama` | Tears of Steel Teaser | `https://download.blender.org/demo/movies/tears-of-steel_teaser.mp4.zip` |

Record the Blender Studio film/project page and exact project license/attribution beside every asset in `docs/demo-vod-sources.md`. Blender's official open-project statement is the initial provenance basis; the executor must also inspect any license or copyright file shipped beside/in each download and record the stricter terms. Do not seed a candidate when its actual file or license check fails; select a replacement only from Blender's official Open Movie catalog and record the replacement before download.

- [ ] **Step 4: Implement safe download, extraction, and idempotent insertion**

Download into `/data/vod/tmp`, cap each response at 4 GiB plus ZIP overhead, allow ZIP extraction of exactly one `.mp4`, reject archive traversal, and pass the extracted stream through `store_vod_upload`. Match existing seed rows by exact category and title; never create duplicates. Store one enabled episode and enabled title per candidate.

Do not convert incompatible codecs. A source packaged as MOV/MKV is not accepted by this fixed manifest unless it can be stream-copied to MP4 without codec conversion and the resulting H.264/AAC file passes the same validator.

- [ ] **Step 5: Run seed and full automated test suites**

```powershell
pytest tests/test_seed_vod_demo.py -q
pytest -q
cd ..\admin-web
pnpm test
pnpm build
cd ..\android-tv
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
```

Expected: all backend, admin, modern Android, and legacy Android checks pass.

- [ ] **Step 6: Deploy migration, services, and seed data**

```powershell
cd C:\agentworks\codexworks\iptv
docker compose build api admin-web
docker compose --profile tools run --rm migrate
docker compose up -d api admin-web nginx
docker compose exec api python -m iptv_api.seed_vod_demo
docker compose ps
```

Expected: PostgreSQL, MediaMTX, API, admin web, and Nginx are healthy; seed reports five validated draft titles.

- [ ] **Step 7: Publish through the normal administrator workflow**

Open `http://127.0.0.1:8080/vod`, verify the five enabled draft titles, and use the existing unified publish command. Confirm terminal `GET /api/v1/terminal/config` contains five VOD titles whose `media_url` values use the terminal's configured server authority and the `/vod-media/` path.

- [ ] **Step 8: Run range, browser, and Android acceptance**

Run `scripts/verify-vod.ps1` to assert all five local URLs return metadata, `206 Partial Content`, and expected byte counts. Use Playwright/browser screenshots at desktop widths to check upload, list, dialogs, and preview without overlap. Install both debug APKs, then verify DPAD catalog navigation, details, playback, pause, 10-second seek, episode switching, automatic next, resume, and offline-from-Internet playback.

For the Android 4.4 box, verify installability, landscape launch, H.264 hardware decode, AAC audio, and progress controls. Record any device codec limitation separately from server delivery failures.

- [ ] **Step 9: Update startup/operator documentation**

Document volume location, accepted codec requirements, 4 GB limit, seed command, unified publication requirement, safe delete sequence, storage usage, APK paths, and the five source attributions.

- [ ] **Step 10: Commit seed and operational verification**

```powershell
git add apps/api/src/iptv_api/seed_vod_demo.py apps/api/tests/test_seed_vod_demo.py docs/demo-vod-sources.md docs/STARTUP_GUIDE.md scripts/verify-vod.ps1
git commit -m "演示：加入五类本地点播资源与验收脚本"
```

### Task 13: Final Regression, Artifact Delivery, and Integration

**Files:**
- Modify only when verification finds a scoped defect in files introduced by Tasks 1-12.
- Create: `artifacts/local-vod-acceptance.md`
- Create: `artifacts/hotel-iptv-modern-vod-debug.apk`
- Create: `artifacts/hotel-iptv-android44-vod-debug.apk`

**Interfaces:**
- Produces: reproducible acceptance evidence, two installable APKs, SHA-256 checksums, and a clean feature commit series ready to merge.

- [ ] **Step 1: Run clean end-to-end verification**

```powershell
docker compose config --quiet
docker compose --profile tools run --rm migrate
docker compose up -d --build
docker compose ps
docker compose exec api pytest -q
cd apps/admin-web; pnpm test; pnpm build; cd ..\..
cd apps/android-tv; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug; cd ..\..
```

Expected: all containers healthy and every automated suite passes.

- [ ] **Step 2: Verify runtime media behavior**

Run the VOD verifier against all five episodes, play each in the admin preview, modern emulator/device, and Android 4.4 box, and verify Internet disconnection does not interrupt already-local media. Confirm deleting a currently published title returns `409`, then disable, publish, and delete one disposable test title successfully.

- [ ] **Step 3: Build and checksum delivery APKs**

Copy only the two newly built APKs into the named artifact paths and calculate SHA-256 with `Get-FileHash`. Record package IDs, min SDK, version names, file sizes, and checksums in `artifacts/local-vod-acceptance.md`.

- [ ] **Step 4: Inspect scope before integration**

```powershell
git status --short
git log --oneline --decorate -15
git diff b5ccfd4..HEAD --stat
```

Verify no pre-existing unrelated file or bulk `artifacts/` content is staged. Review the feature against every section of the approved spec.

- [ ] **Step 5: Commit only the acceptance record and named APKs when requested**

```powershell
git add artifacts/local-vod-acceptance.md artifacts/hotel-iptv-modern-vod-debug.apk artifacts/hotel-iptv-android44-vod-debug.apk
git commit -m "交付：记录本地点播功能验收结果"
```

Do not add any other pre-existing artifact. Use `superpowers:finishing-a-development-branch` to present merge options after verification.
