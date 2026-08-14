# Channel Delete And Published Stream Preview Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add draft-only channel deletion and a centered browser preview that always plays the channel's currently published local stream.

**Architecture:** MediaMTX exposes fMP4 HLS only inside the Compose networks, and the edge Nginx service proxies it under the same-origin `/preview-hls/` path. A focused Vue component owns `hls.js` setup and teardown, while `ChannelsView.vue` maps draft channel IDs to published runtime records and keeps deletion on the existing draft API.

**Tech Stack:** Vue 3, TypeScript, Element Plus, hls.js, Vitest, Python unittest, Nginx, MediaMTX 1.17.1, Docker Compose

## Global Constraints

- Preview only the currently published runtime stream; never preview the draft source URL.
- Deletion changes the draft only and takes runtime effect after unified publish.
- Preserve RTSP over TCP on host port `8554` for set-top boxes.
- Keep MediaMTX HLS port `8888` internal to Docker networks.
- Do not transcode, record, download, or expose playback history.
- UI text is Simplified Chinese and the preview dialog is centered with a stable 16:9 player area.

---

## File Structure

- `infra/mediamtx/mediamtx.yml`: enable on-demand fMP4 HLS on the internal listener.
- `infra/mediamtx/test_config.py`: assert HLS settings and prevent host exposure of port `8888`.
- `infra/nginx/default.conf`: proxy same-origin preview requests to MediaMTX.
- `infra/nginx/test_config.py`: verify the preview proxy and required forwarding behavior.
- `apps/admin-web/package.json`: declare the `hls.js` browser playback dependency.
- `apps/admin-web/pnpm-lock.yaml`: lock the installed `hls.js` version.
- `apps/admin-web/src/components/ChannelPreviewDialog.vue`: own preview states, HLS selection, video events, and cleanup.
- `apps/admin-web/src/components/ChannelPreviewDialog.spec.ts`: cover published-path use, offline/error states, native playback, and HLS cleanup.
- `apps/admin-web/src/views/ChannelsView.vue`: add preview/delete commands and pass the published runtime record to the dialog.
- `apps/admin-web/src/views/ChannelsView.spec.ts`: cover operation behavior and ensure draft paths never drive preview.
- `apps/admin-web/src/styles/index.css`: size the operation column and style the centered 16:9 preview surface.

### Task 1: Internal HLS Output And Same-Origin Proxy

**Files:**
- Modify: `infra/mediamtx/test_config.py`
- Modify: `infra/mediamtx/mediamtx.yml`
- Create: `infra/nginx/test_config.py`
- Modify: `infra/nginx/default.conf`

**Interfaces:**
- Consumes: MediaMTX published paths such as `/live/cctv-1`.
- Produces: same-origin HLS manifests at `/preview-hls/live/cctv-1/index.m3u8` without a host mapping for port `8888`.

- [ ] **Step 1: Write failing MediaMTX and Nginx configuration tests**

Add these assertions to `MediaMtxConfigTest.test_internal_anonymous_permissions_and_api_exposure`:

```python
self.assertIn("hls: true", config)
self.assertIn("hlsAddress: :8888", config)
self.assertIn("hlsVariant: fmp4", config)
self.assertIn("hlsAlwaysRemux: false", config)
self.assertNotRegex(compose, r'"?8888:8888')
```

Create `infra/nginx/test_config.py`:

```python
from pathlib import Path
import re
import unittest


class NginxConfigTest(unittest.TestCase):
    def test_preview_hls_is_proxied_to_internal_mediamtx_listener(self) -> None:
        config = (Path(__file__).with_name("default.conf")).read_text(encoding="utf-8")

        location = re.search(
            r"location /preview-hls/\s*\{(?P<body>.*?)\n\s*\}",
            config,
            re.DOTALL,
        )
        self.assertIsNotNone(location)
        body = location.group("body") if location else ""
        self.assertIn("proxy_pass http://mediamtx:8888/;", body)
        self.assertIn("proxy_http_version 1.1;", body)
        self.assertRegex(body, r"proxy_set_header\s+Host\s+\$http_host;")


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run the configuration tests and verify they fail**

Run:

```powershell
python -m unittest infra.mediamtx.test_config infra.nginx.test_config -v
```

Expected: failures report missing `hls: true` and missing `/preview-hls/` location.

- [ ] **Step 3: Enable internal on-demand fMP4 HLS in MediaMTX**

Replace the current HLS setting in `infra/mediamtx/mediamtx.yml` with:

```yaml
hls: true
hlsAddress: :8888
hlsAlwaysRemux: false
hlsVariant: fmp4
```

Keep `rtspTransports: [tcp]`, `rtspAddress: :8554`, `rtmp: true`, `webrtc: false`, and `pathDefaults.record: false` unchanged.

- [ ] **Step 4: Add the same-origin Nginx proxy**

Insert this location before `location /` in `infra/nginx/default.conf`:

```nginx
location /preview-hls/ {
    proxy_pass http://mediamtx:8888/;
    proxy_http_version 1.1;
    proxy_set_header Host $http_host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

- [ ] **Step 5: Run configuration tests and validate merged Compose**

Run:

```powershell
python -m unittest infra.mediamtx.test_config infra.nginx.test_config -v
docker compose config | Select-String -Pattern "8888:8888|8554:8554"
```

Expected: both test modules pass; merged Compose shows `8554:8554` and does not show `8888:8888`.

- [ ] **Step 6: Commit the media configuration**

```powershell
git add infra/mediamtx/mediamtx.yml infra/mediamtx/test_config.py infra/nginx/default.conf infra/nginx/test_config.py
git commit -m "功能：提供频道预览的内部HLS代理"
```

### Task 2: Focused Channel Preview Player

**Files:**
- Modify: `apps/admin-web/package.json`
- Modify: `apps/admin-web/pnpm-lock.yaml`
- Create: `apps/admin-web/src/components/ChannelPreviewDialog.vue`
- Create: `apps/admin-web/src/components/ChannelPreviewDialog.spec.ts`
- Modify: `apps/admin-web/src/styles/index.css`

**Interfaces:**
- Consumes: `modelValue: boolean`, `channel: { number: number; name: string } | null`, and `stream: RuntimeStream | null`.
- Produces: `update:modelValue` events and HLS requests formed as `/preview-hls${stream.mediaPath}/index.m3u8` only when `stream.pathReady` is true.

- [ ] **Step 1: Install the HLS browser dependency**

Run:

```powershell
pnpm add hls.js
```

Expected: `package.json` declares `hls.js` in dependencies and `pnpm-lock.yaml` is updated.

- [ ] **Step 2: Write failing player component tests**

Create `ChannelPreviewDialog.spec.ts` with a hoisted HLS mock and these concrete cases:

```ts
const hls = vi.hoisted(() => ({
  supported: true,
  callbacks: new Map<string, (...args: unknown[]) => void>(),
  loadSource: vi.fn(),
  attachMedia: vi.fn(),
  destroy: vi.fn(),
  on: vi.fn((event: string, callback: (...args: unknown[]) => void) => {
    hls.callbacks.set(event, callback)
  }),
}))

vi.mock('hls.js', () => ({
  default: class MockHls {
    static isSupported() { return hls.supported }
    static Events = { MANIFEST_PARSED: 'manifestParsed', ERROR: 'error' }
    loadSource = hls.loadSource
    attachMedia = hls.attachMedia
    destroy = hls.destroy
    on = hls.on
  },
}))

const publishedStream = {
  channelId: 'channel-1', number: 1, name: '已发布 CCTV-1',
  mediaPath: '/live/published-cctv-1', state: 'running', retryCount: 0,
  lastError: null, lastStartedAt: 'now', pathReady: true, publishers: 1, readers: 2,
}

it('loads the currently published media path through the same-origin proxy', async () => {
  mount(ChannelPreviewDialog, {
    props: { modelValue: true, channel: { number: 1, name: '草稿名称' }, stream: publishedStream },
    global: { plugins: [ElementPlus] },
  })
  await flushPromises()
  expect(hls.loadSource).toHaveBeenCalledWith('/preview-hls/live/published-cctv-1/index.m3u8')
})

it('shows the offline state without constructing a player', async () => {
  const wrapper = mount(ChannelPreviewDialog, {
    props: { modelValue: true, channel: { number: 2, name: 'CCTV-2' }, stream: null },
    global: { plugins: [ElementPlus] },
  })
  await flushPromises()
  expect(wrapper.text()).toContain('当前已发布频道未在线')
  expect(hls.loadSource).not.toHaveBeenCalled()
})

it('destroys the HLS instance when the dialog closes', async () => {
  const wrapper = mount(ChannelPreviewDialog, {
    props: { modelValue: true, channel: { number: 1, name: 'CCTV-1' }, stream: publishedStream },
    global: { plugins: [ElementPlus] },
  })
  await flushPromises()
  await wrapper.setProps({ modelValue: false })
  await flushPromises()
  expect(hls.destroy).toHaveBeenCalledTimes(1)
})

it('shows a playback error after a fatal HLS failure', async () => {
  const wrapper = mount(ChannelPreviewDialog, {
    props: { modelValue: true, channel: { number: 1, name: 'CCTV-1' }, stream: publishedStream },
    global: { plugins: [ElementPlus] },
  })
  await flushPromises()
  hls.callbacks.get('error')?.('error', { fatal: true })
  await nextTick()
  expect(wrapper.text()).toContain('频道预览失败，请检查本地流状态')
})
```

At the top of the test file import `ElementPlus`, `flushPromises`, `mount`, `nextTick`, Vitest helpers, and `ChannelPreviewDialog`. In `beforeEach`, clear all spies and `hls.callbacks`, set `hls.supported = true`, and mock `HTMLMediaElement.prototype.canPlayType` to return an empty string so Chromium-style playback uses hls.js. Add one native-HLS case that returns `application/vnd.apple.mpegurl` and asserts the video `src`, plus one unsupported case that sets `hls.supported = false` and asserts `当前浏览器不支持频道预览`.

- [ ] **Step 3: Run the component test and verify it fails**

Run:

```powershell
pnpm test -- src/components/ChannelPreviewDialog.spec.ts
```

Expected: FAIL because `ChannelPreviewDialog.vue` does not exist.

- [ ] **Step 4: Implement the preview component**

Create `ChannelPreviewDialog.vue` with these concrete behaviors:

```ts
type PreviewChannel = { number: number; name: string }
type PreviewState = 'idle' | 'loading' | 'playing' | 'offline' | 'unsupported' | 'error'

function previewUrl(mediaPath: string): string {
  const normalized = mediaPath.startsWith('/') ? mediaPath : `/${mediaPath}`
  return `/preview-hls${normalized}/index.m3u8`
}
```

Use a watcher on `modelValue` and `stream`. When open and ready, wait for the video ref, then use native HLS when `video.canPlayType('application/vnd.apple.mpegurl')` is truthy; otherwise create `new Hls()`, subscribe to `MANIFEST_PARSED` and fatal `ERROR`, call `loadSource(previewUrl(stream.mediaPath))`, and attach the video. When closed or unmounted, pause the video, remove its `src`, call `load()`, destroy the HLS instance, and reset state.

Render an Element Plus dialog with `align-center`, `width="min(760px, calc(100vw - 32px))"`, `:close-on-click-modal="false"`, a `<video controls autoplay playsinline>`, and status overlays for loading, offline, unsupported, and error states.

- [ ] **Step 5: Add stable preview styling**

Add global styles that provide:

```css
.channel-preview-surface {
  position: relative;
  width: 100%;
  aspect-ratio: 16 / 9;
  overflow: hidden;
  border-radius: 6px;
  background: #101311;
}

.channel-preview-video {
  width: 100%;
  height: 100%;
  object-fit: contain;
}
```

Center each status overlay inside the fixed player surface and keep text within the viewport on mobile.

- [ ] **Step 6: Run the component tests and type check**

Run:

```powershell
pnpm test -- src/components/ChannelPreviewDialog.spec.ts
pnpm typecheck
```

Expected: all preview tests pass and TypeScript reports no errors.

- [ ] **Step 7: Commit the focused player**

```powershell
git add apps/admin-web/package.json apps/admin-web/pnpm-lock.yaml apps/admin-web/src/components/ChannelPreviewDialog.vue apps/admin-web/src/components/ChannelPreviewDialog.spec.ts apps/admin-web/src/styles/index.css
git commit -m "功能：增加已发布频道流预览组件"
```

### Task 3: Channel Table Preview And Draft Deletion Commands

**Files:**
- Modify: `apps/admin-web/src/views/ChannelsView.spec.ts`
- Modify: `apps/admin-web/src/views/ChannelsView.vue`
- Modify: `apps/admin-web/src/styles/index.css`

**Interfaces:**
- Consumes: `runtime(channel.id)` from `listRuntimeStreams()` and `draftStore.deleteChannel(channel.id)`.
- Produces: preview and delete icon commands in each channel row; passes only the matched `RuntimeStream` to `ChannelPreviewDialog`.

- [ ] **Step 1: Write failing channel operation tests**

Extend the API mock with `deleteChannel: vi.fn()` and initialize it with `mockResolvedValue(undefined)` in `beforeEach`.

Define the page-level preview stub and add it to `mountView()`:

```ts
const ChannelPreviewDialogStub = defineComponent({
  name: 'ChannelPreviewDialog',
  props: {
    modelValue: { type: Boolean, required: true },
    channel: { type: Object, default: null },
    stream: { type: Object, default: null },
  },
  template: '<div v-if="modelValue" data-testid="preview-dialog">频道预览</div>',
})

function mountView() {
  return mount(ChannelsView, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus],
      stubs: { ChannelPreviewDialog: ChannelPreviewDialogStub },
    },
  })
}
```

Add these tests:

```ts
it('previews the published runtime path instead of the draft media path', async () => {
  const wrapper = mountView()
  await flushPromises()
  await wrapper.get('[data-testid="preview-channel-1"]').trigger('click')
  await flushPromises()

  const dialog = wrapper.getComponent(ChannelPreviewDialogStub)
  expect(dialog.props('modelValue')).toBe(true)
  expect(dialog.props('stream')).toMatchObject({
    channelId: 'channel-1',
    mediaPath: '/live/cctv-1',
    pathReady: true,
  })
  expect(dialog.props('stream')).not.toHaveProperty('sourceUrl')
})

it('deletes only the selected channel draft after confirmation', async () => {
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
  const wrapper = mountView()
  await flushPromises()
  await wrapper.get('[data-testid="delete-channel-2"]').trigger('click')
  await flushPromises()

  expect(api.deleteChannel).toHaveBeenCalledWith('channel-2')
  expect(wrapper.find('[data-testid="channel-row-channel-2"]').exists()).toBe(false)
})

it('does not delete when confirmation is cancelled', async () => {
  vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
  const wrapper = mountView()
  await flushPromises()
  await wrapper.get('[data-testid="delete-channel-2"]').trigger('click')
  await flushPromises()
  expect(api.deleteChannel).not.toHaveBeenCalled()
})

it('keeps the channel row and reports an API deletion failure', async () => {
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
  const errorMessage = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
  api.deleteChannel.mockRejectedValueOnce(new Error('删除失败'))
  const wrapper = mountView()
  await flushPromises()
  await wrapper.get('[data-testid="delete-channel-2"]').trigger('click')
  await flushPromises()

  expect(errorMessage).toHaveBeenCalledWith('删除失败')
  expect(wrapper.find('[data-testid="channel-row-channel-2"]').exists()).toBe(true)
})
```

Import `defineComponent`, `ElMessage`, and `ElMessageBox` in the test. Do not mock hls.js in the page test because player behavior is owned by `ChannelPreviewDialog.spec.ts`.

- [ ] **Step 2: Run the channel page tests and verify they fail**

Run:

```powershell
pnpm test -- src/views/ChannelsView.spec.ts
```

Expected: FAIL because preview and delete commands are absent.

- [ ] **Step 3: Add preview selection state and deletion behavior**

In `ChannelsView.vue`:

```ts
const previewOpen = ref(false)
const previewChannel = ref<Pick<ChannelDraft, 'number' | 'name'> | null>(null)
const previewStream = ref<RuntimeStream | null>(null)

function preview(channel: ChannelDraft): void {
  previewChannel.value = { number: channel.number, name: channel.name }
  previewStream.value = runtime(channel.id) ?? null
  previewOpen.value = true
}

async function remove(channel: ChannelDraft): Promise<void> {
  let confirmed = false
  try {
    await ElMessageBox.confirm(
      `确认删除频道“${channel.name}”？删除后将进入待发布草稿。`,
      '删除频道',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
    confirmed = true
    await draftStore.deleteChannel(channel.id)
  } catch (error) {
    if (confirmed) ElMessage.error(safeErrorMessage(error))
  }
}
```

Import `Delete`, `VideoPlay`, `ElMessage`, `ElMessageBox`, and `ChannelPreviewDialog`.

- [ ] **Step 4: Add compact operation buttons and the dialog**

Replace the single edit button with a `.row-actions` wrapper containing:

```vue
<button class="icon-command" :data-testid="`preview-${channel.id}`" title="预览已发布频道" @click="preview(channel)">
  <el-icon><VideoPlay /></el-icon>
</button>
<button class="icon-command edit-command" :data-testid="`edit-${channel.id}`" title="编辑频道" @click="edit(channel)">
  <el-icon><Edit /></el-icon>
</button>
<button class="icon-command danger-command" :data-testid="`delete-${channel.id}`" title="删除频道" @click="remove(channel)">
  <el-icon><Delete /></el-icon>
</button>
```

Mount the preview component after the table section:

```vue
<ChannelPreviewDialog
  v-model="previewOpen"
  :channel="previewChannel"
  :stream="previewStream"
/>
```

Increase the last channel table grid column from `52px` to `104px` and the table minimum width from `790px` to `850px` so all three 28px commands and gaps remain stable.

- [ ] **Step 5: Run channel tests and the full frontend suite**

Run:

```powershell
pnpm test -- src/views/ChannelsView.spec.ts
pnpm test
pnpm build
```

Expected: channel tests pass, all frontend unit tests pass, and the production build completes.

- [ ] **Step 6: Commit channel actions**

```powershell
git add apps/admin-web/src/views/ChannelsView.vue apps/admin-web/src/views/ChannelsView.spec.ts apps/admin-web/src/styles/index.css
git commit -m "功能：增加频道删除与预览操作"
```

### Task 4: Docker Runtime And Browser Acceptance

**Files:**
- Modify only if a verified runtime defect requires a scoped correction to files from Tasks 1-3.

**Interfaces:**
- Consumes: the complete Compose application at `http://localhost:8080` and published local channel paths.
- Produces: verified centered playback and draft-only deletion behavior in the running demo.

- [ ] **Step 1: Rebuild and restart only affected services**

Run:

```powershell
docker compose up -d --build mediamtx admin-web nginx
docker compose ps
```

Expected: `mediamtx`, `admin-web`, and `nginx` are running and healthy; existing API and database services remain running.

- [ ] **Step 2: Verify the HLS manifest is reachable through Nginx**

Use the currently published and ready CCTV-1 runtime path:

```powershell
Invoke-WebRequest -UseBasicParsing http://localhost:8080/preview-hls/live/cctv1/index.m3u8 | Select-Object StatusCode, Content
```

Expected: HTTP `200` and an HLS manifest beginning with `#EXTM3U`. Before running, verify `/live/cctv1` is still reported ready by the runtime streams API; if it is not ready, fix the local publisher before evaluating preview behavior.

- [ ] **Step 3: Run browser acceptance at desktop and mobile widths**

Use Playwright against `http://localhost:8080`:

1. Sign in with the configured local administrator account.
2. Open channel management and click the first ready channel's preview command.
3. Confirm the dialog is centered, the video surface is 16:9, and the video reaches a non-zero `videoWidth` and `videoHeight`.
4. Close the dialog and confirm HLS requests stop.
5. Reopen the dialog at a mobile viewport such as `390x844` and confirm no controls or text overlap.
6. Trigger channel deletion, cancel it, and confirm the row remains.

Save desktop and mobile screenshots under a temporary test-output directory, inspect them, and do not commit them.

- [ ] **Step 4: Run final automated verification**

Run:

```powershell
python infra/mediamtx/test_config.py
python infra/nginx/test_config.py
pnpm --dir apps/admin-web test
pnpm --dir apps/admin-web build
docker compose config --quiet
git diff --check
git status --short
```

Expected: all tests and builds pass, Compose configuration validates, and no uncommitted generated artifacts remain.

- [ ] **Step 5: Commit any acceptance-only correction**

Only when Step 3 exposed a verified defect and a scoped correction was needed:

```powershell
git add infra/mediamtx/mediamtx.yml infra/mediamtx/test_config.py infra/nginx/default.conf infra/nginx/test_config.py apps/admin-web/package.json apps/admin-web/pnpm-lock.yaml apps/admin-web/src/components/ChannelPreviewDialog.vue apps/admin-web/src/components/ChannelPreviewDialog.spec.ts apps/admin-web/src/views/ChannelsView.vue apps/admin-web/src/views/ChannelsView.spec.ts apps/admin-web/src/styles/index.css
git commit -m "修复：完善频道预览运行时表现"
```

If no correction was required, do not create an empty commit.
