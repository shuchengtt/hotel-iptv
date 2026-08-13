# IPTV Admin Web Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a simplified-Chinese web console for one administrator to edit hotel content, channels and announcements as drafts, publish them atomically, and inspect stream and terminal status.

**Architecture:** A Vue single-page application calls the FastAPI `/api/v1/admin` contract through Nginx. Pinia stores authentication and draft state; all edits remain local drafts until the explicit publish command returns a new immutable version.

**Tech Stack:** Vue 3, TypeScript, Vite, Vue Router, Pinia, Element Plus, Axios, Vitest, Vue Test Utils, Playwright.

## Global Constraints

- Simplified Chinese only, desktop-first at 1366x768 with usable behavior down to 1024px.
- One administrator account; unauthenticated routes redirect to `/login`.
- Saving hotel, channel or announcement forms changes draft state only.
- One global publish action displays validation/probe progress and never reports success before the backend commits the version.
- Preserve the previous published version display after a failed publish.
- Use dense operational layouts, 8px-or-smaller radii, Element Plus icons and accessible labels.
- Do not embed, proxy or expose upstream source credentials in browser-visible logs.

---

## File Map

```text
apps/admin-web/
  package.json
  vite.config.ts
  tsconfig.json
  index.html
  src/main.ts
  src/App.vue
  src/router/index.ts
  src/api/http.ts
  src/api/admin.ts
  src/types/contracts.ts
  src/stores/auth.ts
  src/stores/draft.ts
  src/layouts/AdminLayout.vue
  src/components/PageHeader.vue
  src/components/PublishBar.vue
  src/components/StreamStateBadge.vue
  src/views/LoginView.vue
  src/views/DashboardView.vue
  src/views/HotelView.vue
  src/views/ChannelsView.vue
  src/views/AnnouncementsView.vue
  src/views/TerminalsView.vue
  src/views/PublishHistoryView.vue
  src/views/AccountView.vue
  src/styles/index.css
  src/test/setup.ts
  src/**/*.spec.ts
  e2e/admin-publish.spec.ts
```

## Interfaces Consumed

```ts
export type StreamState =
  | 'disabled'
  | 'starting'
  | 'online'
  | 'degraded'
  | 'offline';

export interface ChannelDraft {
  id: string;
  number: number;
  name: string;
  logoUrl: string | null;
  sourceType: 'hls' | 'http_stream' | 'rtsp';
  sourceUrl: string;
  enabled: boolean;
  streamState: StreamState;
  lastError: string | null;
}

export interface AnnouncementDraft {
  id: string;
  title: string;
  summary: string;
  body: string;
  startsAt: string;
  endsAt: string;
  enabled: boolean;
}

export interface PublishResult {
  version: number;
  publishedAt: string;
  changedSections: string[];
}
```

The web client uses the backend endpoints defined in the backend/media plan: `/auth/login`, `/draft/*`, `/publish`, `/runtime/*`, `/terminals`, and `/publish-history`.

### Task 1: Bootstrap the Vue Application and Authenticated Shell

**Files:**
- Create: `apps/admin-web/package.json`
- Create: `apps/admin-web/vite.config.ts`
- Create: `apps/admin-web/tsconfig.json`
- Create: `apps/admin-web/index.html`
- Create: `apps/admin-web/src/main.ts`
- Create: `apps/admin-web/src/App.vue`
- Create: `apps/admin-web/src/router/index.ts`
- Create: `apps/admin-web/src/api/http.ts`
- Create: `apps/admin-web/src/stores/auth.ts`
- Create: `apps/admin-web/src/layouts/AdminLayout.vue`
- Create: `apps/admin-web/src/views/LoginView.vue`
- Test: `apps/admin-web/src/views/LoginView.spec.ts`

- [ ] **Step 1: Write the failing login and route-guard tests**

Assert that a valid login accepts the HTTP-only session cookie, keeps the returned CSRF token in memory and opens `/dashboard`; a 401 shows `用户名或密码错误`; an unauthenticated visit to `/channels` redirects to `/login` after `/session` rejects the cookie.

- [ ] **Step 2: Run the focused test and confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/views/LoginView.spec.ts`

Expected: FAIL because the shell, store and view do not exist.

- [ ] **Step 3: Implement the application shell**

Create a fixed left navigation with dashboard, hotel information, channel management, announcements, terminals, publish history and account security. Configure Axios with credentials, attach the in-memory CSRF token to mutating requests, and clear client session state on 401. Use a password input and a single primary login command.

- [ ] **Step 4: Run tests and static checks**

Run: `pnpm --dir apps/admin-web vitest run src/views/LoginView.spec.ts && pnpm --dir apps/admin-web exec vue-tsc --noEmit`

Expected: PASS with no TypeScript errors.

- [ ] **Step 5: Commit the shell**

```powershell
git add apps/admin-web
git commit -m "前端：搭建IPTV管理端登录与导航"
```

### Task 2: Implement Typed API Contracts and Draft State

**Files:**
- Create: `apps/admin-web/src/types/contracts.ts`
- Create: `apps/admin-web/src/api/admin.ts`
- Create: `apps/admin-web/src/stores/draft.ts`
- Test: `apps/admin-web/src/stores/draft.spec.ts`

- [x] **Step 1: Write failing draft-store tests**

Test initial loading from `/api/v1/admin/draft`, mutation of each section, `dirtySections`, and reset to the latest server draft. Verify that source URLs remain in memory and are never persisted in `localStorage`.

- [x] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/stores/draft.spec.ts`

Expected: FAIL because the contracts and store are absent.

- [x] **Step 3: Implement API and store**

Expose typed methods for hotel, channels, announcements, assets, probe, publish, runtime status, terminals and history. Normalize backend snake_case at the API boundary and keep components camelCase-only.

- [x] **Step 4: Verify behavior**

Run: `pnpm --dir apps/admin-web vitest run src/stores/draft.spec.ts && pnpm --dir apps/admin-web exec vue-tsc --noEmit`

Expected: PASS.

- [x] **Step 5: Commit draft infrastructure**

```powershell
git add apps/admin-web/src/types apps/admin-web/src/api apps/admin-web/src/stores
git commit -m "前端：实现管理端草稿状态与接口契约"
```

### Task 3: Build Hotel Information and Asset Editing

**Files:**
- Create: `apps/admin-web/src/views/HotelView.vue`
- Create: `apps/admin-web/src/components/PageHeader.vue`
- Test: `apps/admin-web/src/views/HotelView.spec.ts`

- [x] **Step 1: Write failing form tests**

Cover required hotel name, welcome message, phone, address, description, logo upload and gallery upload. Assert that `保存草稿` calls the draft endpoint and does not call `/publish`.

- [x] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/views/HotelView.spec.ts`

Expected: FAIL because the view is absent.

- [x] **Step 3: Implement the hotel editor**

Use a compact two-column form above 1200px and one column below it. Restrict image MIME types and size before upload; render returned asset URLs as actual thumbnails with remove controls.

- [x] **Step 4: Verify form behavior**

Run: `pnpm --dir apps/admin-web vitest run src/views/HotelView.spec.ts`

Expected: PASS.

- [x] **Step 5: Commit hotel editing**

```powershell
git add apps/admin-web/src/views/HotelView.vue apps/admin-web/src/components/PageHeader.vue apps/admin-web/src/views/HotelView.spec.ts
git commit -m "前端：实现酒店图文草稿编辑"
```

### Task 4: Build Channel Management and Source Probing

**Files:**
- Create: `apps/admin-web/src/views/ChannelsView.vue`
- Create: `apps/admin-web/src/components/StreamStateBadge.vue`
- Test: `apps/admin-web/src/views/ChannelsView.spec.ts`

- [x] **Step 1: Write failing channel tests**

Cover the eight seeded CCTV rows, reordering, enable toggle, source type/URL editing, source probe, logo upload and validation of unique channel numbers. Confirm the UI masks URL user-info and query secrets in any error display.

- [x] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/views/ChannelsView.spec.ts`

Expected: FAIL because the view does not exist.

- [x] **Step 3: Implement the channel table and editor drawer**

Use a scan-friendly table with number, logo, name, source type, enabled state, runtime state and actions. Put detailed editing and probe results in one drawer; disable `保存草稿` until validation passes.

- [x] **Step 4: Verify channel behavior**

Run: `pnpm --dir apps/admin-web vitest run src/views/ChannelsView.spec.ts`

Expected: PASS.

- [x] **Step 5: Commit channel management**

```powershell
git add apps/admin-web/src/views/ChannelsView.vue apps/admin-web/src/components/StreamStateBadge.vue apps/admin-web/src/views/ChannelsView.spec.ts
git commit -m "前端：实现频道草稿与信号源检测"
```

### Task 5: Build Scheduled Announcement Management

**Files:**
- Create: `apps/admin-web/src/views/AnnouncementsView.vue`
- Test: `apps/admin-web/src/views/AnnouncementsView.spec.ts`

- [ ] **Step 1: Write failing announcement tests**

Cover create, edit, disable and delete; require title, body, start time and end time; reject `endsAt <= startsAt`; show current status as `未开始`, `展示中`, `已结束` or `已停用`.

- [ ] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/views/AnnouncementsView.spec.ts`

Expected: FAIL.

- [ ] **Step 3: Implement list and editor dialog**

Use a sortable table and a single editor dialog. Save ISO-8601 values with the browser's explicit offset and show dates in Asia/Shanghai local time.

- [ ] **Step 4: Verify announcement behavior**

Run: `pnpm --dir apps/admin-web vitest run src/views/AnnouncementsView.spec.ts`

Expected: PASS.

- [ ] **Step 5: Commit announcement management**

```powershell
git add apps/admin-web/src/views/AnnouncementsView.vue apps/admin-web/src/views/AnnouncementsView.spec.ts
git commit -m "前端：实现定时公告草稿管理"
```

### Task 6: Implement Unified Publish Workflow

**Files:**
- Create: `apps/admin-web/src/components/PublishBar.vue`
- Create: `apps/admin-web/src/views/PublishHistoryView.vue`
- Test: `apps/admin-web/src/components/PublishBar.spec.ts`
- Test: `apps/admin-web/src/views/PublishHistoryView.spec.ts`

- [ ] **Step 1: Write failing publish tests**

Assert that dirty sections appear in the persistent publish bar; publish requires confirmation; one click sends one request; concurrent clicks are blocked; success clears dirty state and displays the returned version; failure preserves draft state and previous published version.

- [ ] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/components/PublishBar.spec.ts src/views/PublishHistoryView.spec.ts`

Expected: FAIL.

- [ ] **Step 3: Implement publish and history UI**

Render progress stages `校验配置`, `检测信号源`, `切换直播流`, `通知终端`. Show backend field errors next to their sections and a compact history table with version, actor, time, changed sections and result.

- [ ] **Step 4: Verify atomic UI semantics**

Run: `pnpm --dir apps/admin-web vitest run src/components/PublishBar.spec.ts src/views/PublishHistoryView.spec.ts`

Expected: PASS.

- [ ] **Step 5: Commit publish flow**

```powershell
git add apps/admin-web/src/components/PublishBar.vue apps/admin-web/src/views/PublishHistoryView.vue apps/admin-web/src/components/PublishBar.spec.ts apps/admin-web/src/views/PublishHistoryView.spec.ts
git commit -m "前端：实现统一发布与版本记录"
```

### Task 7: Add Dashboard, Runtime and Terminal Views

**Files:**
- Create: `apps/admin-web/src/views/DashboardView.vue`
- Create: `apps/admin-web/src/views/TerminalsView.vue`
- Create: `apps/admin-web/src/views/AccountView.vue`
- Test: `apps/admin-web/src/views/DashboardView.spec.ts`
- Test: `apps/admin-web/src/views/TerminalsView.spec.ts`
- Test: `apps/admin-web/src/views/AccountView.spec.ts`

- [ ] **Step 1: Write failing monitoring tests**

Cover online/offline channel totals, FFmpeg restart/error visibility, registered/online terminal totals, terminal app/config versions, last-seen time and manual refresh. Cover logout and password change with current password, matching new-password confirmation and session invalidation. Assert upstream secrets are absent from rendered diagnostics.

- [ ] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web vitest run src/views/DashboardView.spec.ts src/views/TerminalsView.spec.ts src/views/AccountView.spec.ts`

Expected: FAIL.

- [ ] **Step 3: Implement operational views**

Use small metric blocks followed by full-width status tables. Refresh every 10 seconds while visible, stop polling when hidden, and expose log tails in a drawer with copy and refresh icon controls. Keep account security as a compact form and return to login after password change or logout.

- [ ] **Step 4: Verify monitoring views**

Run: `pnpm --dir apps/admin-web vitest run src/views/DashboardView.spec.ts src/views/TerminalsView.spec.ts src/views/AccountView.spec.ts`

Expected: PASS.

- [ ] **Step 5: Commit monitoring**

```powershell
git add apps/admin-web/src/views/DashboardView.vue apps/admin-web/src/views/TerminalsView.vue apps/admin-web/src/views/*.spec.ts
git commit -m "前端：补充直播与终端运行监控"
```

### Task 8: Complete Styling and Browser Workflow Tests

**Files:**
- Create: `apps/admin-web/src/styles/index.css`
- Create: `apps/admin-web/e2e/admin-publish.spec.ts`
- Modify: `apps/admin-web/src/main.ts`
- Modify: `apps/admin-web/package.json`

- [ ] **Step 1: Write the failing Playwright workflow**

Mock or seed the API, then log in, edit hotel text, edit one channel source, add a scheduled announcement, publish version 2, and verify the dashboard reflects version 2. Add screenshots at 1366x768 and 1024x768 and assert no horizontal overflow.

- [ ] **Step 2: Confirm failure**

Run: `pnpm --dir apps/admin-web exec playwright test e2e/admin-publish.spec.ts`

Expected: FAIL before styling and complete wiring.

- [ ] **Step 3: Implement responsive styles and test hooks**

Define neutral surfaces with distinct green success, amber warning and red error states. Keep controls at stable dimensions, prevent table action wrapping, and provide tooltips for icon-only actions.

- [ ] **Step 4: Run complete web verification**

```powershell
pnpm --dir apps/admin-web vitest run
pnpm --dir apps/admin-web exec vue-tsc --noEmit
pnpm --dir apps/admin-web run build
pnpm --dir apps/admin-web exec playwright test
```

Expected: unit tests, type checking, build and browser workflow all PASS; screenshots contain no overlap or clipped controls.

- [ ] **Step 5: Commit the verified web console**

```powershell
git add apps/admin-web
git commit -m "前端：完成IPTV管理端交互与浏览器验收"
```

## Admin Web Plan Completion Gate

Run:

```powershell
pnpm --dir apps/admin-web vitest run
pnpm --dir apps/admin-web exec vue-tsc --noEmit
pnpm --dir apps/admin-web run build
pnpm --dir apps/admin-web exec playwright test
```

Expected: all checks pass and the captured desktop layouts show a usable Chinese management workflow with draft changes isolated until publication.
