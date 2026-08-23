# Task 8 Report: Windows Recording Disk Watch and Recovery

## Scope

- Base commit: `e899f2781df30b1a801e59ccdcfa69dca68724ce`
- Added a workspace-scoped recording-disk watcher and explicit scheduled-task helper.
- Kept live `mediamtx`, API, Nginx, and all volumes outside watcher lifecycle operations.

## TDD Evidence

Before implementation, the focused command failed as intended because the watcher did not exist:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
```

The failure was `Recording watcher script should exist before its behavior can be tested.`

After implementation, the same command completed successfully with:

```text
recording-watch tests passed
```

The tests cover literal path resolution, NTFS validation, writable-directory probing, the 30-second default poll interval, state-transition-only start/stop calls, disk recovery, and workspace-owned PID checks. Empty, filesystem-root, unresolved, and non-NTFS paths are rejected.

## Delivered Behavior

- `scripts/recording-watch.ps1` reads `.env` as plain text, preferring a non-empty process `IPTV_RECORDINGS_PATH`; it never evaluates `.env` content.
- A resolved path must be a non-root NTFS directory. The writability probe creates a unique file within the configured directory and deletes only that same exact file with `Remove-Item -LiteralPath`.
- State is recorded under `.runtime/recording-watch.state.json`. A transition to available starts only `recorder-mediamtx` and `recording-manager`; a transition from available to unavailable stops only those services. Unchanged state makes no Compose call.
- `scripts/dev.ps1` starts at most one watcher using hidden `Start-Process` and stores `.runtime/recording-watch.pid.json`. It validates existing metadata against the process command line and discovers an existing owned watcher if metadata is missing.
- `scripts/stop.ps1` stops a watcher only after workspace command-line validation, then stops only the two recording services. It does not call Compose when no recording path is configured.
- `scripts/status.ps1` reports watcher, recording disk, profile services, live Compose services, HTTP, and RTSP separately. Optional recording services do not determine the live-service exit status.
- `scripts/register-recording-watch-task.ps1` explicitly registers an idempotent, workspace-hashed Windows startup task after confirming the watcher path is absolute and inside this workspace. Normal development startup never registers it.

## Verification

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
# recording-watch tests passed

# PowerShell parser check for all changed scripts
# recording-watch.ps1, register-recording-watch-task.ps1, dev.ps1, stop.ps1, status.ps1 parsed

powershell -NoProfile -ExecutionPolicy Bypass -File scripts/status.ps1
```

The non-destructive status check performed no start, stop, deletion, or scheduled-task registration. It reported watcher and recording disk unavailable and the current worktree Compose services unavailable, then exited `1`; `HTTP 8080` and `RTSP 8554` remained reachable, indicating those listeners belong to a different Compose project or runtime instance.

`git diff --check` completed without whitespace errors. Static inspection confirms no `docker compose down`, volume deletion, `.env` evaluation, or watcher control of live MediaMTX/API/Nginx.
