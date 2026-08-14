# Hotel IPTV Logo Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Generate one modern, text-free Hotel IPTV mark and use it consistently in the PC admin UI and Android TV application.

**Architecture:** A transparent 1024 x 1024 PNG is the visual source of truth. Deterministic Pillow exports produce the web and Android raster resources; existing Vue and Android resource references consume those files without introducing a new runtime dependency.

**Tech Stack:** Built-in Image Generation, PNG with alpha, Pillow, Vue 3/Vite, Android resources/Gradle.

## Global Constraints

- The logo contains no text, letters, watermark, antenna, remote control, or realistic building detail.
- The mark combines a simplified hotel doorway with a negative-space play triangle.
- The style is flat, modern, geometric, symmetric, and vector-friendly.
- Use deep graphite `#182126` for the doorway and bright cyan-green `#20D3A5` for the playback core.
- Do not use gradients, shadows, glow, texture, or stacked outlines.
- Keep all important content inside the central 72% square safe area.
- Preserve unrelated working-tree changes.

---

### Task 1: Generate and validate the master artwork

**Files:**
- Create: `assets/brand/iptv-logo-master.png`
- Create: `apps/admin-web/public/brand/iptv-logo.png`
- Create: `apps/admin-web/public/favicon.png`
- Create: `apps/android-tv/app/src/main/res/drawable-nodpi/app_icon.png`
- Create: `apps/android-tv/app/src/main/res/drawable-nodpi/tv_banner.png`

**Interfaces:**
- Consumes: the approved design specification in `docs/superpowers/specs/2026-08-14-iptv-logo-design.md`.
- Produces: transparent master artwork plus fixed raster resources referenced by Tasks 2 and 3.

- [ ] **Step 1: Generate the transparent master with the built-in image tool**

Use this exact prompt:

```text
Use case: logo-brand
Asset type: shared PC admin and Android TV application logo
Primary request: Create a modern text-free logo that combines a simplified hotel doorway or entrance with a negative-space video play triangle.
Style/medium: flat geometric vector-friendly brand mark, crisp edges, symmetric and compact
Composition/framing: centered square composition; mark occupies 72% of a 1:1 canvas; generous even safe area for Android adaptive cropping
Color palette: deep graphite #182126 for the doorway structure and bright cyan-green #20D3A5 for the playback core
Background: genuinely transparent
Constraints: recognizable at 24 px; no text, no letters, no watermark; no gradients, shadows, glow, texture, television antenna, remote control, or realistic building detail
```

- [ ] **Step 2: Inspect the generated image**

Open the generated PNG with `view_image` and reject it if the alpha background, doorway silhouette, play triangle, symmetry, or safe area does not match the constraints.

- [ ] **Step 3: Save the selected master in the workspace**

Copy the selected built-in output to `assets/brand/iptv-logo-master.png` without modifying its alpha channel.

- [ ] **Step 4: Export deterministic platform assets**

Use Pillow with `Image.Resampling.LANCZOS` to create:

```text
apps/admin-web/public/brand/iptv-logo.png                 256 x 256 transparent
apps/admin-web/public/favicon.png                        64 x 64 transparent
apps/android-tv/app/src/main/res/drawable-nodpi/app_icon.png 512 x 512, #F4F7F8 background, centered mark
apps/android-tv/app/src/main/res/drawable-nodpi/tv_banner.png 320 x 180, #182126 background, centered 112 x 112 mark
```

- [ ] **Step 5: Validate output dimensions and alpha**

Run a Pillow inspection and require the master/web files to report mode `RGBA`, while all five files report their exact planned dimensions.

### Task 2: Integrate the PC admin logo

**Files:**
- Modify: `apps/admin-web/src/layouts/AdminLayout.vue`
- Modify: `apps/admin-web/src/views/LoginView.vue`
- Modify: `apps/admin-web/src/styles/index.css`
- Modify: `apps/admin-web/index.html`
- Test: `apps/admin-web/src/views/LoginView.spec.ts`

**Interfaces:**
- Consumes: `/brand/iptv-logo.png` and `/favicon.png` from Task 1.
- Produces: a consistent visual mark in the sidebar, login screen, and browser tab.

- [ ] **Step 1: Write the failing login logo assertion**

Add a test that mounts `LoginView` and requires:

```ts
expect(wrapper.get('[data-testid="brand-logo"]').attributes('src')).toBe('/brand/iptv-logo.png')
```

- [ ] **Step 2: Run the test and verify it fails**

Run: `pnpm --dir apps/admin-web test -- src/views/LoginView.spec.ts`

Expected: FAIL because `[data-testid="brand-logo"]` does not exist.

- [ ] **Step 3: Replace the placeholder marks**

Replace both `IP` text spans in `AdminLayout.vue` and `LoginView.vue` with:

```vue
<img class="brand-mark" src="/brand/iptv-logo.png" alt="" data-testid="brand-logo" />
```

Keep `aria-hidden="true"` on the sidebar image because adjacent visible text already names the product.

- [ ] **Step 4: Adapt the image styling and favicon**

Update `.brand-mark` to use `object-fit: contain`, `padding: 5px`, and `background: #f4f7f8`; remove text-only color/font declarations. Add `<link rel="icon" type="image/png" href="/favicon.png" />` in `index.html`.

- [ ] **Step 5: Run PC verification**

Run:

```powershell
pnpm --dir apps/admin-web test
pnpm --dir apps/admin-web typecheck
pnpm --dir apps/admin-web build
```

Expected: all tests pass, typecheck exits 0, and Vite emits the production bundle.

### Task 3: Integrate and verify Android TV artwork

**Files:**
- Delete: `apps/android-tv/app/src/main/res/drawable/app_icon.xml`
- Delete: `apps/android-tv/app/src/main/res/drawable/tv_banner.xml`
- Consume: `apps/android-tv/app/src/main/res/drawable-nodpi/app_icon.png`
- Consume: `apps/android-tv/app/src/main/res/drawable-nodpi/tv_banner.png`
- Verify: `apps/android-tv/app/src/main/AndroidManifest.xml`

**Interfaces:**
- Consumes: `@drawable/app_icon` and `@drawable/tv_banner` PNG resources from Task 1.
- Produces: unchanged Android manifest resource identifiers backed by the new artwork.

- [ ] **Step 1: Remove the superseded vector placeholders**

Delete the two XML drawables so each Android resource name has exactly one implementation.

- [ ] **Step 2: Verify manifest references**

Confirm `AndroidManifest.xml` still contains:

```xml
android:icon="@drawable/app_icon"
android:banner="@drawable/tv_banner"
```

- [ ] **Step 3: Build Android debug APK**

Run from `apps/android-tv`:

```powershell
.\gradlew.bat :app:assembleDebug
```

Expected: `BUILD SUCCESSFUL` and `app/build/outputs/apk/debug/app-debug.apk` exists.

- [ ] **Step 4: Perform final visual checks**

Inspect the 64 px favicon, 256 px web logo, 512 px Android icon, and 320 x 180 TV banner. Confirm the play triangle and doorway remain intact, no text appears, and Android-safe cropping leaves the mark complete.

- [ ] **Step 5: Commit only logo-related files**

Stage the master, exported assets, Vue/CSS/HTML changes, Android resources, tests, this plan, and the approved spec. Do not stage the pre-existing channel-preview changes.

