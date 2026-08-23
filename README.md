# Hotel IPTV

## Channel Catch-up Verification

Channel catch-up recording is optional. The live stack remains usable without a recording disk or recording-profile containers. Recording requires a dedicated writable NTFS directory outside the repository; do not point `IPTV_RECORDINGS_PATH` at a volume root, the project checkout, or a disk containing unrelated data.

1. Create the recording directory on the additional disk and set `IPTV_RECORDINGS_PATH` in `.env`.
2. Start the normal project services and the recording watcher. The watcher starts and stops only the recording profile when the configured disk becomes available or disappears.
3. Use `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/status.ps1` to inspect the watcher, disk, live services, recording profile, HTTP readiness, and RTSP listener.
4. Run the baseline smoke check before enabling the recording profile:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-catchup.ps1 -Phase Baseline
```

5. `-Phase Full` acquires the recording watcher's workspace mutex for its whole lifecycle. Under that mutex it refuses to run if an owned watcher is live, verifies baseline readiness with recording absent, rechecks for a watcher, starts only `recorder-mediamtx` and `recording-manager` after validating the configured disk, waits for their storage/runtime readiness, performs recording checks, then stops only those services even if `compose up` partially fails. It never stops a watcher automatically; stop or wait for the watcher yourself before running `Full`. `-Phase Recording` remains available when the profile has already been started externally and never stops it.

6. Set terminal credentials in the current shell and run against a reserved published test channel. The disable/enable helpers must change and restore only that channel; restoration is attempted even when the disable helper fails.

```powershell
$env:IPTV_VERIFY_DEVICE_ID = '<terminal UUID>'
$env:IPTV_VERIFY_TERMINAL_TOKEN = '<terminal bearer token>'
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-catchup.ps1 `
  -Phase Full `
  -ChannelId '<reserved test channel UUID>' `
  -DisableChannelScript 'C:\verified\disable-test-channel.ps1' `
  -EnableChannelScript 'C:\verified\enable-test-channel.ps1'
```

The verifier records each published channel's finalized-recording state before polling and requires a strictly newer finalized segment for the selected channel within two minutes. Recorder paths must be local RTSP/TCP, `record: true`, and runtime source-ready. It validates terminal ranges/manifest calls, local MP4 bytes, retained media after the explicit test-channel disable, and restoration. Use `-DryRun` to validate the command and local prerequisites without starting runtime work.

After the recording profile is deliberately stopped for a disk-loss or cleanup check, run the baseline phase again to prove `/health/ready` remains available while the recorder services are absent.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-catchup.ps1 -DryRun
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-catchup.ps1 -DryRun
```

## Combined Load Test

`scripts/catchup_load_test.py` uses real terminal API requests and continuously reads API-generated relative `/playback/get` MP4 blocks. It accepts only a loopback or private-LAN HTTP(S) origin: host plus an optional port, with no path other than `/`, query, fragment, userinfo, quotes, or control characters. It requires terminal authentication, defaults to 20 sessions for 30 minutes, and caps overrides at those values. It emits JSON with startup latency, response failures, bytes, disconnects, and sustained throughput.

`scripts/load-test-catchup.ps1` runs the existing RTSP client and the catch-up client together. It requires at least ten dynamic recorder paths that are local RTSP/TCP, `record: true`, and source-ready before it starts. It queries that state through the recording-profile network, captures MediaMTX path/session counts, Docker CPU/memory, available Windows disk counters, API/Nginx error lines, process exit codes, and the catch-up client report under `.runtime`. The API base URL, device ID, and terminal token are passed to the Python client only through its child environment (`IPTV_API_BASE_URL`, `IPTV_LOAD_DEVICE_ID`, and `IPTV_LOAD_TERMINAL_TOKEN`), not its command line. Its generated RTSP container name is unique, and cleanup stops only the two processes and container started by that invocation.

```powershell
$env:IPTV_LOAD_DEVICE_ID = '<terminal UUID>'
$env:IPTV_LOAD_TERMINAL_TOKEN = '<terminal bearer token>'
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-catchup.ps1 `
  -ApiBaseUrl 'http://127.0.0.1:8080' `
  -ChannelId '<reserved recorded channel UUID>' `
  -LiveSessions 100 -CatchupSessions 20 -DurationMinutes 30
```

Do not run the 30-minute load command until a valid local recording manifest exists. For development, use lower session counts and a shorter positive duration; the bounds remain enforced. Runtime acceptance also requires an additional recording disk, running project services, a published recording channel, and an Android target for each client. This host currently has none of those runtime prerequisites, so it cannot produce acceptance evidence and must not add `artifacts/channel-catchup-acceptance.md`.

## Automated Checks

```powershell
python scripts/catchup_load_test.tests.py
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-catchup.tests.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-catchup.tests.ps1
python infra/mediamtx/test_config.py
python infra/recorder-mediamtx/test_config.py
python infra/nginx/test_config.py
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
```

Run the API, admin web, and Android suites from their application directories when their toolchains are installed. Client-device acceptance remains a separate runtime step and must record actual measurements rather than inferred results.
