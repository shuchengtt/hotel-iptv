# IPTV Channel Unicast and Multicast Sources Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add server-side selectable unicast and multicast channel inputs, retain both configurations, publish only CCTV1 through CCTV10 on unicast first, and leave the supplied multicast settings as an unpublished draft until packets are available.

**Architecture:** `DraftChannel` retains the current unicast fields and gains an active source mode plus multicast address and port. Published snapshots carry both configurations while runtime resolves exactly one `StreamSpec`; Android continues receiving local MediaMTX RTSP/HLS URLs. Historical snapshots default to unicast, and publish probes only new or changed stream specifications.

**Tech Stack:** Python 3.12, FastAPI, Pydantic 2, SQLAlchemy 2, Alembic, PostgreSQL 16, FFmpeg, MediaMTX, Vue 3, TypeScript, Element Plus, Vitest, Docker Desktop, Android Media3.

**Spec:** `docs/superpowers/specs/2026-08-20-multicast-channel-sources-design.md`

## Global Constraints

- Deployment remains a Windows 11 single-machine demo using Docker Desktop.
- Multicast is ingested by the server; Android TV does not join multicast groups directly.
- Runtime uses exactly one selected mode and never falls back automatically.
- Relay remains stream-copy only; do not add video or audio transcoding.
- Existing unicast URLs and credentials remain stored when multicast is selected.
- Historical published versions without `source_mode` resolve as unicast.
- Failed multicast probe or candidate readiness must leave the current published version unchanged.
- Only CCTV1 through CCTV10 are enabled; every other channel remains stored and disabled.
- Preserve the unrelated existing working-tree changes in Android playback, source probing, stream commands, and MediaMTX configuration. Stage and commit only files belonging to each task.
- Do not publish the multicast draft while host and container packet counts remain zero.
- Run `docker compose` commands from the repository root, `pnpm` commands from `apps/admin-web`, and Gradle commands from `apps/android-tv`.

---

## File Map

### API and database

- Create `apps/api/alembic/versions/0007_channel_multicast_sources.py`: schema columns, constraints, and reversible defaults.
- Modify `apps/api/src/iptv_api/models.py`: ORM fields and database constraints.
- Modify `apps/api/src/iptv_api/routes/admin_content.py`: draft API fields, validation, persistence, and selected-source probe projection.
- Modify `apps/api/src/iptv_api/schemas.py`: versioned private snapshot fields.
- Create `apps/api/src/iptv_api/services/source_input.py`: shared source type and canonical UDP multicast URL builder.
- Modify `apps/api/src/iptv_api/services/probe.py`: internal UDP multicast source type and FFprobe/FFmpeg input generation.
- Modify `apps/api/src/iptv_api/services/streams.py`: UDP multicast FFmpeg command and historical snapshot resolution.
- Modify `apps/api/src/iptv_api/services/publish.py`: multicast snapshot resolution and changed-source-only probing.
- Modify `apps/api/tests/test_drafts.py`: API, persistence, validation, and snapshot tests.
- Modify `apps/api/tests/test_probe.py`: multicast command and route tests.
- Modify `apps/api/tests/test_streams.py`: multicast runtime and legacy snapshot tests.
- Modify `apps/api/tests/test_publish.py`: changed-source probing and multicast rollback tests.

### Admin web

- Modify `apps/admin-web/src/types/contracts.ts`: `SourceMode` and multicast fields.
- Modify `apps/admin-web/src/api/admin.ts`: snake-case API mapping and request payloads.
- Modify `apps/admin-web/src/api/admin.spec.ts`: mapping tests.
- Modify `apps/admin-web/src/stores/draft.spec.ts`: typed channel fixture compatibility.
- Modify `apps/admin-web/src/views/ChannelsView.vue`: mode column, segmented control, conditional fields, validation, and patch generation.
- Modify `apps/admin-web/src/views/ChannelsView.spec.ts`: mode switching and validation tests.

### Deployment data

- No seed channel is deleted.
- Apply controlled SQL transactions after a PostgreSQL backup to normalize numbers, disable non-target channels, populate multicast endpoints, and finally select multicast only in the unpublished draft.

---

### Task 0: Verify and Commit the Existing Playback Baseline

**Files:**
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt`
- Modify: `apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt`
- Modify: `apps/api/src/iptv_api/services/probe.py`
- Modify: `apps/api/src/iptv_api/services/streams.py`
- Modify: `apps/api/tests/test_probe.py`
- Modify: `apps/api/tests/test_streams.py`
- Modify: `infra/mediamtx/mediamtx.yml`

**Interfaces:**
- Produces the verified one-player Android baseline, low-latency buffer settings, strict source decode probe, corrupt-packet discard, and on-demand HLS behavior on which multicast work depends.
- Does not change channel data or source addresses.

- [ ] **Step 1: Review the existing patch boundaries**

```powershell
git diff -- apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt apps/api/src/iptv_api/services/probe.py apps/api/src/iptv_api/services/streams.py apps/api/tests/test_probe.py apps/api/tests/test_streams.py infra/mediamtx/mediamtx.yml
git diff --quiet -- apps/android-tv/app/build.gradle.kts; $LASTEXITCODE
```

Expected: the seven listed files contain the prior scoped fix; `build.gradle.kts` has no semantic diff and is not staged.

- [ ] **Step 2: Create the disposable API database and run the complete baseline suite**

```powershell
docker exec iptv-implementation-postgres-1 dropdb --if-exists -U iptv iptv_multicast_test
docker exec iptv-implementation-postgres-1 createdb -U iptv iptv_multicast_test
docker compose build api migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest -v
```

Expected: complete API suite passes.

- [ ] **Step 3: Verify Android and MediaMTX baseline**

```powershell
./gradlew.bat testDebugUnitTest assembleDebug
python -m pytest ../../infra/mediamtx/test_config.py -v
```

Expected: Android unit tests and APK assembly pass; MediaMTX configuration tests pass.

- [ ] **Step 4: Commit only the existing baseline fix**

```powershell
git add -- apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt apps/api/src/iptv_api/services/probe.py apps/api/src/iptv_api/services/streams.py apps/api/tests/test_probe.py apps/api/tests/test_streams.py infra/mediamtx/mediamtx.yml
git diff --cached --check
git commit -m "修复：降低直播播放资源占用并过滤坏包"
```

Expected: the design and baseline fixes are separate commits, and no channel source data changed.

---

### Task 1: Persist Dual Source Configuration

**Files:**
- Create: `apps/api/alembic/versions/0007_channel_multicast_sources.py`
- Modify: `apps/api/src/iptv_api/models.py`
- Modify: `apps/api/src/iptv_api/routes/admin_content.py`
- Test: `apps/api/tests/test_drafts.py`

**Interfaces:**
- Produces: `DraftChannel.source_mode: str`, `DraftChannel.multicast_address: str`, and `DraftChannel.multicast_port: int | None`.
- Produces API fields: `source_mode`, `multicast_address`, and `multicast_port` on channel create, read, and patch.
- Consumes existing unicast fields unchanged.

- [ ] **Step 1: Write failing draft API tests**

Add tests that patch a channel with a valid group and reject incomplete or non-multicast values:

```python
response = await client.patch(
    f"/api/v1/admin/draft/channels/{channel.id}",
    headers=csrf_headers,
    json={
        "source_mode": "multicast",
        "multicast_address": "239.3.1.129",
        "multicast_port": 8008,
    },
)
assert response.status_code == 200
assert response.json()["source_mode"] == "multicast"
assert response.json()["multicast_address"] == "239.3.1.129"
assert response.json()["multicast_port"] == 8008

invalid = await client.patch(
    f"/api/v1/admin/draft/channels/{channel.id}",
    headers=csrf_headers,
    json={"source_mode": "multicast", "multicast_address": "192.168.1.10"},
)
assert invalid.status_code == 422
```

Also assert that changing `source_mode` does not alter `source_url`, encrypted password, or encrypted headers.

- [ ] **Step 2: Run the focused tests and confirm they fail**

```powershell
docker exec iptv-implementation-postgres-1 dropdb --if-exists -U iptv iptv_multicast_test
docker exec iptv-implementation-postgres-1 createdb -U iptv iptv_multicast_test
docker compose build api migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest tests/test_drafts.py -k "multicast or dual_source" -v
```

Expected: failures for unknown request fields or missing ORM attributes.

- [ ] **Step 3: Add migration and ORM fields**

Create revision `0007_channel_multicast_sources` with `down_revision = "0006_channel_classification"`. Add:

```python
op.add_column(
    "draft_channels",
    sa.Column("source_mode", sa.String(16), nullable=False, server_default="unicast"),
)
op.add_column(
    "draft_channels",
    sa.Column("multicast_address", sa.String(45), nullable=False, server_default=""),
)
op.add_column(
    "draft_channels",
    sa.Column("multicast_port", sa.Integer(), nullable=True),
)
op.create_check_constraint(
    "ck_draft_channels_source_mode",
    "draft_channels",
    "source_mode IN ('unicast', 'multicast')",
)
op.create_check_constraint(
    "ck_draft_channels_multicast_port",
    "draft_channels",
    "multicast_port IS NULL OR multicast_port BETWEEN 1 AND 65535",
)
```

Downgrade drops both constraints before dropping the three columns. Mirror the fields and constraints in `DraftChannel`.

- [ ] **Step 4: Add request validation and persistence**

Extend channel models with:

```python
source_mode: Literal["unicast", "multicast"] = "unicast"
multicast_address: str = Field(default="", max_length=45)
multicast_port: int | None = Field(default=None, ge=1, le=65535)
```

Add one helper used by create and patch:

```python
def _validate_multicast_source(mode: str, address: str, port: int | None) -> None:
    if not address and mode == "unicast":
        return
    try:
        parsed = ipaddress.IPv4Address(address)
    except ipaddress.AddressValueError as exc:
        raise ValueError("组播地址必须是有效的 IPv4 地址") from exc
    if not parsed.is_multicast:
        raise ValueError("组播地址必须位于 IPv4 组播范围")
    if port is None:
        raise ValueError("组播端口不能为空")
```

Validate the effective post-patch values, persist all three fields, and return them from `_channel_read`.

- [ ] **Step 5: Run draft tests and migration checks**

```powershell
docker compose build api migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest tests/test_drafts.py -v
```

Expected: draft tests pass and the new migration applies on the disposable test database.

- [ ] **Step 6: Commit the persistence contract**

```powershell
git add -- apps/api/alembic/versions/0007_channel_multicast_sources.py apps/api/src/iptv_api/models.py apps/api/src/iptv_api/routes/admin_content.py apps/api/tests/test_drafts.py
git commit -m "后端：增加频道单播与组播双源配置"
```

---

### Task 2: Probe and Relay UDP Multicast Inputs

**Files:**
- Create: `apps/api/src/iptv_api/services/source_input.py`
- Modify: `apps/api/src/iptv_api/services/probe.py`
- Modify: `apps/api/src/iptv_api/services/streams.py`
- Modify: `apps/api/src/iptv_api/routes/admin_content.py`
- Test: `apps/api/tests/test_probe.py`
- Test: `apps/api/tests/test_streams.py`

**Interfaces:**
- Extends `SourceType` to `Literal["hls", "http_stream", "rtsp", "udp_multicast"]`.
- Produces `multicast_source_url(address: str, port: int) -> str`.
- Selected-source probe receives `SourceCredentials(source_type="udp_multicast", source_url=<udp URL>, ...)`.
- Stream relay remains `-c copy` to MediaMTX.

- [ ] **Step 1: Write failing command-generation tests**

Add a probe command assertion:

```python
source = SourceCredentials(
    source_type="udp_multicast",
    source_url="udp://@239.3.1.129:8008?reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000",
    source_username=None,
    source_password_encrypted=None,
    source_headers_encrypted={},
)
command = SourceProbe().build_command(source)
assert command[-1].startswith("udp://@239.3.1.129:8008?")
```

Add a stream command assertion that checks the UDP URL appears after `-i`, `-c copy` remains present, and `-rtsp_transport tcp` is absent.

- [ ] **Step 2: Run the command tests and confirm they fail**

```powershell
docker compose build api
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest tests/test_probe.py tests/test_streams.py -k multicast -v
```

Expected: source type validation rejects `udp_multicast`.

- [ ] **Step 3: Add a canonical multicast URL builder**

Create `services/source_input.py` and import its type and helper from probe, streams, and the admin route:

```python
from typing import Literal

SourceType = Literal["hls", "http_stream", "rtsp", "udp_multicast"]

def multicast_source_url(address: str, port: int) -> str:
    query = "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
    return f"udp://@{address}:{port}?{query}"
```

- [ ] **Step 4: Extend probe and stream command handling**

Accept `udp_multicast` in both source type aliases. Do not add HTTP headers, credentials, or RTSP transport flags for multicast. Continue using the existing strict decode check so a socket join without decodable media is not considered compatible.

In `StreamManager.build_command`, explicitly accept `udp_multicast` before the unsupported-type branch and leave the output block unchanged:

```python
elif spec.source_type == "udp_multicast":
    pass
elif spec.source_type != "hls":
    raise ValueError("不支持的直播源类型")
```

- [ ] **Step 5: Probe the selected draft source**

In `probe_channel`, construct unicast credentials exactly as today when `source_mode == "unicast"`. For multicast, construct credentials from the canonical UDP URL with no username, password, or headers.

- [ ] **Step 6: Run probe and stream test suites**

```powershell
docker compose build api
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest tests/test_probe.py tests/test_streams.py -v
```

Expected: all tests pass, including the existing corrupt-packet and low-latency stream-copy assertions.

- [ ] **Step 7: Commit multicast input support**

```powershell
git add -- apps/api/src/iptv_api/services/source_input.py apps/api/src/iptv_api/services/probe.py apps/api/src/iptv_api/services/streams.py apps/api/src/iptv_api/routes/admin_content.py apps/api/tests/test_probe.py apps/api/tests/test_streams.py
git commit -m "后端：支持探测和转封装组播输入"
```

---

### Task 3: Version and Publish the Selected Source

**Files:**
- Modify: `apps/api/src/iptv_api/schemas.py`
- Modify: `apps/api/src/iptv_api/services/publish.py`
- Modify: `apps/api/src/iptv_api/services/streams.py`
- Test: `apps/api/tests/test_drafts.py`
- Test: `apps/api/tests/test_publish.py`
- Test: `apps/api/tests/test_streams.py`

**Interfaces:**
- Private snapshot fields: `source_mode`, `multicast_address`, and `multicast_port`, in addition to all existing encrypted unicast fields.
- Missing `source_mode` means `unicast`.
- `_stream_specs(version)` resolves one active input per enabled channel.
- `_source_credentials(version, channel_ids)` returns credentials only for requested channel IDs.

- [ ] **Step 1: Write failing snapshot compatibility tests**

Add assertions that a new snapshot contains both source configurations and that a legacy version resolves unchanged:

```python
private = snapshot.private_source_payload["channels"][0]
assert private["source_mode"] == "multicast"
assert private["multicast_address"] == "239.3.1.129"
assert private["multicast_port"] == 8008
assert "source_url_encrypted" in private
```

Create a legacy private payload without `source_mode` and assert `load_current_stream_specs` produces the original HLS/HTTP/RTSP `StreamSpec`.

- [ ] **Step 2: Write failing changed-source publish tests**

Add one test where only channel metadata or enabled rows change and assert the probe is not called for unchanged `StreamSpec` values. Add one test that switches a channel to multicast, forces probe failure, and asserts:

```python
assert await get_current_published_version(db_session) == previous
assert manager.restored_specs == old_specs
assert ws_hub.events == []
```

- [ ] **Step 3: Run focused publish tests and confirm they fail**

```powershell
docker compose build api
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest tests/test_drafts.py tests/test_publish.py tests/test_streams.py -k "snapshot or legacy or changed or multicast" -v
```

Expected: missing snapshot fields, unsupported source type, or excessive probe calls.

- [ ] **Step 4: Write both configurations into the private snapshot**

Extend `build_published_snapshot` private channel objects with the three new fields. Keep unicast encryption unchanged and keep multicast fields out of `public_payload`.

- [ ] **Step 5: Resolve the selected source with legacy fallback**

Add a small resolver used by both publish and startup loading:

```python
def _source_mode(private: Mapping[str, object]) -> str:
    mode = private.get("source_mode", "unicast")
    if mode not in {"unicast", "multicast"}:
        raise ValueError("已发布直播源模式无效")
    return cast(str, mode)
```

For multicast, validate the persisted address and port and build a `StreamSpec` using `udp_multicast`. For unicast, preserve the current decrypt and credential behavior.

- [ ] **Step 6: Probe only changed stream specifications**

Reorder `PublishService.publish` so it resolves `changed_specs` before probing:

```python
new_specs = _stream_specs(candidate)
changed_specs = _changed_specs(old_specs, new_specs)
changed_ids = {spec.channel_id for spec in changed_specs}
await self._probe_all(candidate, changed_ids)
```

Change `_source_credentials` to accept `channel_ids: set[UUID]` and filter private channels by ID. An empty set returns an empty list and performs no probe calls. Candidate startup and readiness already use `changed_specs`; retain that behavior.

- [ ] **Step 7: Run all publish, stream, and draft tests**

```powershell
docker compose build api
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest tests/test_drafts.py tests/test_publish.py tests/test_streams.py -v
```

Expected: all tests pass, including rollback and concurrent publish tests.

- [ ] **Step 8: Commit versioned source selection**

```powershell
git add -- apps/api/src/iptv_api/schemas.py apps/api/src/iptv_api/services/publish.py apps/api/src/iptv_api/services/streams.py apps/api/tests/test_drafts.py apps/api/tests/test_publish.py apps/api/tests/test_streams.py
git commit -m "后端：按发布版本选择频道活动源"
```

---

### Task 4: Map Dual Sources in the Admin Client

**Files:**
- Modify: `apps/admin-web/src/types/contracts.ts`
- Modify: `apps/admin-web/src/api/admin.ts`
- Test: `apps/admin-web/src/api/admin.spec.ts`
- Test: `apps/admin-web/src/stores/draft.spec.ts`

**Interfaces:**
- Produces `SourceMode = 'unicast' | 'multicast'`.
- Extends `ChannelDraft` with `sourceMode`, `multicastAddress`, and `multicastPort`.
- Maps to API keys `source_mode`, `multicast_address`, and `multicast_port`.

- [ ] **Step 1: Extend the API test fixture and assertions first**

Add response fixture fields:

```typescript
source_mode: 'multicast',
multicast_address: '239.3.1.129',
multicast_port: 8008,
```

Assert mapped values and outbound patch keys:

```typescript
expect(channel).toMatchObject({
  sourceMode: 'multicast',
  multicastAddress: '239.3.1.129',
  multicastPort: 8008,
})
expect(httpMock.patch).toHaveBeenCalledWith(
  '/draft/channels/channel-1',
  expect.objectContaining({
    source_mode: 'multicast',
    multicast_address: '239.3.1.129',
    multicast_port: 8008,
  }),
)
```

- [ ] **Step 2: Run the API client test and confirm it fails**

```powershell
pnpm test -- src/api/admin.spec.ts
```

Expected: mapped multicast fields are undefined.

- [ ] **Step 3: Implement TypeScript contracts and mapping**

Add the type and fields, extend `ChannelApi`, `mapChannel`, and `channelPayload`, and initialize `sourceMode: 'unicast'`, `multicastAddress: ''`, and `multicastPort: null` in the `ChannelDraft` fixture in `draft.spec.ts`. Use `number | null` for `multicastPort` so an unconfigured draft is represented without a sentinel port.

- [ ] **Step 4: Run tests and type checking**

```powershell
pnpm test -- src/api/admin.spec.ts
pnpm test -- src/stores/draft.spec.ts
pnpm typecheck
```

Expected: both commands succeed.

- [ ] **Step 5: Commit admin contract mapping**

```powershell
git add -- apps/admin-web/src/types/contracts.ts apps/admin-web/src/api/admin.ts apps/admin-web/src/api/admin.spec.ts apps/admin-web/src/stores/draft.spec.ts
git commit -m "管理端：映射频道单播与组播配置"
```

---

### Task 5: Add Source Mode Controls to Channel Management

**Files:**
- Modify: `apps/admin-web/src/views/ChannelsView.vue`
- Modify: `apps/admin-web/src/views/ChannelsView.spec.ts`

**Interfaces:**
- Consumes the `ChannelDraft` fields from Task 4.
- Produces an `接入方式` list column and a segmented `单播/组播` editor control.
- Existing save and probe API methods remain unchanged.

- [ ] **Step 1: Write failing rendering and validation tests**

Add a multicast channel fixture, open its editor, and assert:

```typescript
expect(wrapper.get('[data-testid="source-mode-multicast"]').attributes('aria-pressed')).toBe('true')
expect(wrapper.get('[data-testid="multicast-address"]').exists()).toBe(true)
expect(wrapper.get('[data-testid="multicast-port"]').exists()).toBe(true)
expect(wrapper.find('[data-testid="channel-source-url"]').exists()).toBe(false)
```

Switch to multicast with `192.168.1.10` or no port, click save, and assert the Chinese validation message is displayed and `saveChannel` is not called.

- [ ] **Step 2: Run the view test and confirm it fails**

```powershell
pnpm test -- src/views/ChannelsView.spec.ts
```

Expected: source mode controls and multicast inputs do not exist.

- [ ] **Step 3: Implement the list and editor controls**

Add `sourceMode`, `multicastAddress`, and `multicastPort` to the reactive form. Add the fields to `changedPatch`. Use two icon/text command buttons as a segmented control with stable width and `aria-pressed`; render unicast controls only for unicast and multicast controls only for multicast.

Show `单播` or `组播` in the list. Keep the table scannable by replacing the current `源类型` cell with `接入方式 / 协议`, for example `单播 · HLS` or `组播 · UDP`.

- [ ] **Step 4: Add client-side multicast validation**

Validate all IPv4 octets, first octet range 224 through 239, and port range 1 through 65535 when multicast is selected. Use messages `请输入有效的 IPv4 组播地址` and `请输入 1 至 65535 的组播端口`.

- [ ] **Step 5: Run admin view tests and build**

```powershell
pnpm test -- src/views/ChannelsView.spec.ts
pnpm test
pnpm build
```

Expected: all Vitest tests and the production TypeScript/Vite build pass.

- [ ] **Step 6: Commit the channel management UI**

```powershell
git add -- apps/admin-web/src/views/ChannelsView.vue apps/admin-web/src/views/ChannelsView.spec.ts
git commit -m "管理端：增加频道单播组播切换"
```

---

### Task 6: Verify the Full Feature on a Disposable Database

**Files:**
- No source changes expected.

**Interfaces:**
- Verifies Tasks 1 through 5 together before touching the demo database.

- [ ] **Step 1: Create and migrate a disposable database**

```powershell
docker exec iptv-implementation-postgres-1 createdb -U iptv iptv_multicast_test
docker compose build api migrate
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test migrate
```

- [ ] **Step 2: Run the complete API suite**

```powershell
docker compose run --rm -e DATABASE_URL=postgresql+asyncpg://iptv:iptv-local-password@postgres:5432/iptv_multicast_test api python -m pytest -v
```

Expected: all API tests pass against the disposable database.

- [ ] **Step 3: Run complete admin verification**

```powershell
pnpm test
pnpm build
```

Expected: all tests and production build pass.

- [ ] **Step 4: Inspect migration and remove only the disposable database**

```powershell
docker exec iptv-implementation-postgres-1 psql -U iptv -d iptv_multicast_test -c "SELECT source_mode, count(*) FROM draft_channels GROUP BY source_mode;"
docker exec iptv-implementation-postgres-1 dropdb -U iptv iptv_multicast_test
```

Expected before removal: existing seeded channels report `unicast`. Run `Remove-Item Env:DATABASE_URL -ErrorAction SilentlyContinue` if a previous shell command set an override.

---

### Task 7: Deploy Stage 1 and Prepare the Multicast Draft

**Files:**
- Runtime database and Docker images only.

**Interfaces:**
- Produces current published configuration containing only CCTV1 through CCTV10 using unchanged unicast inputs.
- Produces a pending draft with the ten supplied multicast endpoints selected.

- [ ] **Step 1: Back up the demo database**

```powershell
$stamp=Get-Date -Format 'yyyyMMdd-HHmmss'
New-Item -ItemType Directory -Force artifacts | Out-Null
docker exec iptv-implementation-postgres-1 pg_dump -U iptv -d iptv -Fc -f "/tmp/iptv-before-multicast-$stamp.dump"
docker cp "iptv-implementation-postgres-1:/tmp/iptv-before-multicast-$stamp.dump" "artifacts/iptv-before-multicast-$stamp.dump"
Get-Item "artifacts/iptv-before-multicast-$stamp.dump" | Select-Object FullName,Length
```

Expected: the dump exists and has a non-zero length. Remove only `/tmp/iptv-before-multicast-$stamp.dump` from the PostgreSQL container after the copied artifact is verified.

- [ ] **Step 2: Build, migrate, and restart affected services**

```powershell
docker compose build api admin-web migrate
docker compose run --rm migrate
docker compose up -d api admin-web nginx
docker compose ps
```

Expected: API, admin web, Nginx, PostgreSQL, and MediaMTX are healthy.

- [ ] **Step 3: Populate multicast endpoints while retaining unicast mode**

Run one PostgreSQL transaction. First move all affected channel numbers into a temporary range to avoid unique conflicts, then assign final values:

```sql
BEGIN;
UPDATE draft_channels
SET enabled = false;

UPDATE draft_channels
SET number = number + 1000
WHERE slug IN ('cctv1','cctv2','cctv3','cctv4','cctv5','cctv5plus','cctv6','cctv7','cctv8','cctv9','cctv10');

UPDATE draft_channels
SET number = CASE slug
    WHEN 'cctv1' THEN 1 WHEN 'cctv2' THEN 2 WHEN 'cctv3' THEN 3
    WHEN 'cctv4' THEN 4 WHEN 'cctv5' THEN 5 WHEN 'cctv6' THEN 6
    WHEN 'cctv7' THEN 7 WHEN 'cctv8' THEN 8 WHEN 'cctv9' THEN 9
    WHEN 'cctv10' THEN 10 WHEN 'cctv5plus' THEN 55 END,
    enabled = slug IN ('cctv1','cctv2','cctv3','cctv4','cctv5','cctv6','cctv7','cctv8','cctv9','cctv10'),
    source_mode = 'unicast',
    multicast_address = CASE slug
    WHEN 'cctv1' THEN '239.3.1.129' WHEN 'cctv2' THEN '239.3.1.60'
    WHEN 'cctv3' THEN '239.3.1.172' WHEN 'cctv4' THEN '239.3.1.105'
    WHEN 'cctv5' THEN '239.3.1.173' WHEN 'cctv6' THEN '239.3.1.174'
    WHEN 'cctv7' THEN '239.3.1.61' WHEN 'cctv8' THEN '239.3.1.175'
    WHEN 'cctv9' THEN '239.3.1.62' WHEN 'cctv10' THEN '239.3.1.63'
    ELSE multicast_address END,
    multicast_port = CASE slug
    WHEN 'cctv1' THEN 8008 WHEN 'cctv2' THEN 8084 WHEN 'cctv3' THEN 8001
    WHEN 'cctv4' THEN 8092 WHEN 'cctv5' THEN 8001 WHEN 'cctv6' THEN 8001
    WHEN 'cctv7' THEN 8104 WHEN 'cctv8' THEN 8001 WHEN 'cctv9' THEN 8112
    WHEN 'cctv10' THEN 8116 ELSE multicast_port END
WHERE slug IN ('cctv1','cctv2','cctv3','cctv4','cctv5','cctv5plus','cctv6','cctv7','cctv8','cctv9','cctv10');
COMMIT;
```

Execute through `docker exec ... psql` using a temporary `.sql` file created with `apply_patch`, then delete only that known temporary file after verifying its absolute path is inside the repository.

- [ ] **Step 4: Verify Stage 1 draft data before publishing**

```sql
SELECT number, slug, enabled, source_mode, multicast_address, multicast_port
FROM draft_channels
ORDER BY number;
```

Expected: exactly ten enabled rows with numbers 1 through 10; CCTV5+ is 55 and disabled; every selected row is still unicast; all supplied endpoints are present.

- [ ] **Step 5: Publish Stage 1 through the authenticated admin workflow**

Use the Web admin `统一发布` action. Verify the publish job succeeds and the terminal configuration returns exactly numbers 1 through 10. Do not bypass the publish service by writing `published_versions` directly.

- [ ] **Step 6: Select multicast only in the pending draft**

After Stage 1 succeeds, run:

```sql
UPDATE draft_channels
SET source_mode = 'multicast'
WHERE slug IN ('cctv1','cctv2','cctv3','cctv4','cctv5','cctv6','cctv7','cctv8','cctv9','cctv10');
```

Do not invoke unified publish after this update.

- [ ] **Step 7: Verify published/draft separation**

Verify all of the following:

```text
Published terminal config: 10 channels, local RTSP URLs, unicast source version.
Draft channel config: 10 enabled channels selected as multicast with supplied endpoints.
Other draft channels: retained and disabled.
Current published version pointer: unchanged after creating the multicast draft.
```

---

### Task 8: Final Runtime and Repository Verification

**Files:**
- No new files expected unless a failing test requires a scoped correction.

**Interfaces:**
- Confirms the user-visible Stage 1 state and documents the blocked Stage 3 multicast gate.

- [ ] **Step 1: Re-run multicast packet checks without changing network configuration**

Join all ten groups on the host Ethernet IPv4 address for ten seconds and record packet and byte counts. If the host still receives zero packets, record Stage 3 as blocked and do not attempt multicast publication.

- [ ] **Step 2: Verify Docker and stream runtime state**

```powershell
docker compose ps
docker stats --no-stream
docker top iptv-implementation-api-1 -eo pid,args
```

Expected: only ten production FFmpeg publisher commands remain after Stage 1 finalization; disabled channel processes are stopped.

- [ ] **Step 3: Verify terminal configuration and Android compatibility**

Fetch the authenticated terminal configuration or inspect it through the installed app. Confirm ten channel numbers, unchanged local `rtsp://<server>:8554/live/<slug>` URLs, and no multicast address in the public payload.

- [ ] **Step 4: Run repository checks**

```powershell
git diff --check
git status --short
```

Run focused Android tests because the worktree already contains player changes:

```powershell
./gradlew.bat testDebugUnitTest assembleDebug
```

Expected: no whitespace errors; API/admin tests already pass; Android unit tests and APK assembly pass.

- [ ] **Step 5: Commit any deployment script or verification correction separately**

If no source correction was required, do not create an empty commit. If a scoped correction was required, stage only its files and use a message describing that correction.

- [ ] **Step 6: Report the exact final state**

Report:

```text
Current published channel count and numbers.
Draft active source modes and multicast endpoints.
Host/container multicast packet evidence.
Test and build totals.
Commit hashes.
Stage 3 blocker, if multicast remains unreachable.
```
