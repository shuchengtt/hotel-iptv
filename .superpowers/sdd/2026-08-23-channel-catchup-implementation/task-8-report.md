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

## Review Fix Round 1

### PID Ownership and PID Reuse

- Replaced command-line substring matching with a fail-closed validator that reads `Win32_Process.ExecutablePath`, parses the Windows command line with `CommandLineToArgvW`, accepts only `powershell.exe` or `pwsh.exe`, and permits only the watcher host options used by this workspace.
- The parsed `-File` and `-WorkspaceRoot` values are resolved through `Get-Item -LiteralPath` and must equal the current canonical watcher script and workspace paths.
- PID metadata now records the process `CreationTime`. Status and stop operations require the exact creation time as well as the exact executable and arguments, preventing a reused PID from being trusted.
- `stop.ps1` re-runs the complete ownership test immediately before `Stop-Process` and leaves the process untouched when either validation fails.

### Watcher Transition Failures

- Start and stop Compose errors are caught within `Invoke-RecordingWatchCycle`; the watcher process continues polling.
- Failure state is written under `.runtime/` with the original successful availability value, a failure reason containing the Compose error, and `LastFailure`. The next poll retries the same transition.

### Concurrent Development Startup

- `dev.ps1` now runs watcher discovery, hidden `Start-Process`, creation-time retrieval, and PID metadata write under a workspace-hashed `Local\\IPTV-RecordingWatch-*` named mutex.
- The mutex has a bounded timeout, fails closed, releases in `finally`, and has an injectable factory seam. The focused test holds a fake mutex and proves that the launch action does not run.

### Regression Evidence

The expanded PowerShell test suite first failed because the precise watcher command validator did not exist. After implementation it passed:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
# recording-watch tests passed
```

New coverage rejects a substring watcher-path impostor, a non-PowerShell executable, a different workspace argument, and a creation-time mismatch. It also verifies start and stop Compose failures persist/report their errors, retain the previous state, and retry on the next poll.

All changed scripts parsed successfully. The non-destructive status check again performed no lifecycle action; it reported the watcher/disk/current Compose services unavailable and exited `1`, while the separate HTTP and RTSP listeners remained reachable.

## Fix Round 2

### Exact Mutex Namespace

- Extracted `Get-RecordingWatchStartupMutexName()` and changed the actual named-mutex value to `Local\IPTV-RecordingWatch-<hash>`. In PowerShell, backslash is literal, so the source now supplies exactly one namespace separator.
- Added a factory-seam test that captures the exact name passed to the mutex constructor and verifies it has one `Local\` separator, the expected workspace hash, and one factory invocation.

### Shared Singleton Launcher

- Added `scripts/start-recording-watch.ps1`, a dedicated launcher that starts no Compose services and only invokes the shared watcher singleton routine.
- Moved mutex acquisition, owned-process metadata validation/discovery, hidden watcher launch, creation-time capture, and PID metadata write into `Start-WorkspaceRecordingWatch()` in `scripts/recording-watch.ps1`.
- `scripts/dev.ps1` invokes the launcher after the normal development stack startup. `scripts/register-recording-watch-task.ps1` now validates and schedules the same launcher, never `recording-watch.ps1` directly. Scheduled-task registration remains explicit and idempotent.

### Regression Evidence

The expanded test first failed because the mutex-name helper did not exist. After the shared launcher was added:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
# recording-watch tests passed
```

The launcher test injects its process list, process lookup, hidden start delegate, and mutex factory. It confirms the first caller writes creation-time metadata and a second caller using the same workspace metadata does not issue a duplicate launch. Static checks confirm both development and scheduled startup target `start-recording-watch.ps1` and that the task action does not target the watcher directly.

All relevant scripts parsed successfully. The non-destructive status command again reported the current watcher/disk/Compose services unavailable and exited `1`; the existing separate HTTP and RTSP listeners remained reachable.
