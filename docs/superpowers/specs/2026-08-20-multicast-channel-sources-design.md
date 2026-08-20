# IPTV Channel Unicast and Multicast Source Design

## Status

Approved in chat on 2026-08-20.

## Context

The system currently stores one unicast source per channel. The API runs FFmpeg in a Docker Desktop Linux container, remuxes the selected source to MediaMTX, and publishes local RTSP/HLS URLs to Android TV clients.

The requested change adds a multicast source alongside the existing unicast source. An administrator selects exactly one active source mode and publishes it as a versioned configuration. Android TV continues consuming the server's local RTSP stream; it does not join the multicast group directly.

The supplied multicast endpoints are syntactically valid IPv4 multicast addresses, but a ten-second receive test on the host Ethernet interface `192.168.81.140/22` received zero packets for all ten groups. The implementation must therefore preserve the current working published version when multicast validation fails.

## Goals

- Store both unicast and multicast source settings for every channel.
- Select either unicast or multicast as the single active source mode.
- Keep Android TV playback on the existing local RTSP/HLS contract.
- Keep strict behavior: multicast failure does not fall back to unicast automatically.
- Retain all existing channel records while enabling only CCTV1 through CCTV10.
- Normalize CCTV1 through CCTV10 to channel numbers 1 through 10.
- Preserve atomic publish and rollback behavior.
- Support historical published versions that contain only the legacy unicast fields.

## Non-Goals

- Direct multicast playback on Android TV.
- Automatic unicast fallback.
- Transcoding or repairing the input stream.
- Deleting disabled channels.
- Solving operator VLAN, IGMP, switch, or Docker Desktop multicast routing outside the application.

## Selected Approach

Use explicit dual-source fields on `DraftChannel`.

- Existing `source_type`, `source_url`, username, password, and headers remain the unicast configuration.
- Add `source_mode`, `multicast_address`, and `multicast_port`.
- `source_mode` is either `unicast` or `multicast`.
- Publishing stores both source configurations plus the selected mode in the private version snapshot.
- Runtime resolution converts the selected source into one `StreamSpec`.

This is preferred over a generic source list because only two fixed modes are required. It is preferred over adding UDP to the existing source type because that would discard the alternate unicast configuration.

## Data Model

Add an Alembic migration with the following columns:

| Column | Type | Default | Notes |
| --- | --- | --- | --- |
| `source_mode` | `varchar(16)` | `unicast` | Required; check constraint allows `unicast` or `multicast`. |
| `multicast_address` | `varchar(45)` | empty string | IPv4 multicast address when configured. |
| `multicast_port` | integer, nullable | null | Valid range is 1 through 65535. |

Application validation uses `ipaddress.IPv4Address` and requires `is_multicast` for non-empty multicast addresses. A channel selected for multicast requires both a valid address and a port. Unicast validation continues to enforce the selected HLS, HTTP, or RTSP URL scheme.

Existing rows migrate to `source_mode=unicast`; no source URLs or credentials are rewritten.

## API Contract

Draft channel read, create, and patch contracts add:

```json
{
  "source_mode": "unicast",
  "multicast_address": "239.3.1.129",
  "multicast_port": 8008
}
```

Rules:

- Both source configurations may be saved regardless of active mode.
- The active mode must have a complete, valid configuration before it can be published.
- The channel probe endpoint probes only the currently selected source mode.
- Multicast address and port are returned unmasked because they do not contain credentials.
- Existing unicast passwords, headers, and protected URL data retain current masking behavior.

## Published Snapshot Compatibility

New private channel snapshots retain the legacy unicast fields and add:

```json
{
  "source_mode": "multicast",
  "multicast_address": "239.3.1.129",
  "multicast_port": 8008
}
```

Readers treat a missing `source_mode` as `unicast`, allowing rollback and restart from historical versions. Public channel payloads remain unchanged because terminals do not need source credentials or multicast settings.

## Stream Runtime

Add the internal source type `udp_multicast` for resolved runtime and probe specifications. A multicast source resolves to a URL equivalent to:

```text
udp://@239.3.1.129:8008?reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000
```

FFmpeg continues mapping the first video stream and optional first audio stream, using stream copy and publishing FLV/RTMP to MediaMTX. The existing corrupt-packet discard and timestamp generation options remain enabled.

The runtime never changes modes automatically. If the multicast input stops, the channel follows the existing reconnect and error-state behavior.

An optional multicast local-interface setting may be added for native Linux deployments. It must not assume that a Windows host IP can be bound from inside the Docker Desktop container.

## Publish Behavior

Publishing remains atomic:

1. Build a versioned snapshot.
2. Resolve stream specifications.
3. Probe only new or changed stream specifications.
4. Start and validate candidate streams for new or changed specifications.
5. Activate validated streams.
6. Promote the version pointer.
7. Stop streams removed by the new version.

Probing only new or changed sources prevents an unchanged legacy source from blocking metadata-only changes or channel disablement. Every switch from unicast to multicast changes the `StreamSpec`, so all selected multicast inputs must still pass probe and candidate readiness checks.

On any failure, candidate streams are stopped, old production streams are restored, and the previous published version remains current.

## Admin UI

The channel list adds an `接入方式` column with `单播` or `组播`.

The edit drawer adds a segmented source-mode control:

- `单播`: displays source type, URL, username, password, and existing headers behavior.
- `组播`: displays multicast IPv4 address and UDP port.

The probe action and validation messages refer to the selected mode. The UI does not imply that a syntactically valid multicast address is currently receiving packets.

No Android TV model, configuration contract, or player change is required.

## CCTV Channel Migration

The channel records are retained and updated as follows:

| Published number | Channel | Multicast endpoint |
| --- | --- | --- |
| 1 | CCTV-1 | `239.3.1.129:8008` |
| 2 | CCTV-2 | `239.3.1.60:8084` |
| 3 | CCTV-3 | `239.3.1.172:8001` |
| 4 | CCTV-4 | `239.3.1.105:8092` |
| 5 | CCTV-5 | `239.3.1.173:8001` |
| 6 | CCTV-6 | `239.3.1.174:8001` |
| 7 | CCTV-7 | `239.3.1.61:8104` |
| 8 | CCTV-8 | `239.3.1.175:8001` |
| 9 | CCTV-9 | `239.3.1.62:8112` |
| 10 | CCTV-10 | `239.3.1.63:8116` |

`CCTV5+` moves to channel number 55 and is disabled. Every other CCTV and satellite channel is disabled but retained.

The migration identifies channels by stable slug, not by the current numeric position, because CCTV5+ currently occupies number 6.

## Staged Rollout

### Stage 1: ten-channel unicast publication

1. Apply the schema and application changes.
2. Normalize channel numbers.
3. Enable only CCTV1 through CCTV10 and keep their active mode as unicast.
4. Publish this configuration so Android TV immediately lists only the ten requested channels.

### Stage 2: pending multicast draft

1. Save all ten multicast endpoints.
2. Change the ten draft channels to multicast mode.
3. Probe the endpoints.
4. Do not publish while the host receives zero multicast packets.

### Stage 3: multicast activation

After the network delivers multicast traffic to the server environment, probe all ten channels and publish once. The atomic publish gate ensures that a partial multicast rollout is not promoted.

## Docker Desktop Constraint

The current API container uses a Docker bridge egress network. Windows currently receives no packets for the supplied groups, and inbound LAN multicast through WSL/Docker has not been demonstrated. Passing application tests does not prove multicast reachability.

Before Stage 3, verification must prove both:

1. The Windows Ethernet interface receives packets after joining each group.
2. The API container's FFmpeg receives and identifies the corresponding video and audio streams.

If the host receives packets but the container does not, multicast ingress requires a separate network solution, such as a native host relay or a deployment on Linux with direct LAN interface access. That work is outside this feature unless separately approved.

## Testing

### API

- Migration defaults existing rows to unicast.
- Multicast IPv4 and port validation.
- Draft create, read, and patch round trips both source configurations.
- Probe command generation for UDP multicast.
- Stream command generation retains stream copy.
- Legacy published snapshots resolve to unicast.
- New snapshots resolve the selected mode only.
- Changed-source-only publish probing.
- Failed multicast candidate leaves the current version unchanged.
- Disabled channels are omitted from the published public payload.

### Admin Web

- API mapping for new fields.
- Source-mode control conditionally displays the correct editor.
- Validation rejects non-multicast IPv4 addresses and invalid ports.
- Changed patch includes mode and multicast fields.
- Probe uses the persisted selected mode.

### Runtime

- Confirm only CCTV1 through CCTV10 are present in the Stage 1 terminal configuration.
- Confirm all other channel records still exist and are disabled.
- Confirm ten local RTSP media paths remain unchanged.
- Record host and container packet counts before any Stage 3 publication.

## Acceptance Criteria

- Admin can save both a unicast source and a multicast endpoint for one channel.
- Admin can select exactly one active mode.
- Runtime starts only the selected mode and never falls back automatically.
- CCTV1 through CCTV10 use channel numbers 1 through 10.
- CCTV5+ is number 55 and disabled.
- All channels outside CCTV1 through CCTV10 are disabled but retained.
- Stage 1 publishes a ten-channel terminal configuration without changing Android playback URLs.
- The multicast draft contains the ten supplied endpoints.
- Multicast publication is blocked while the endpoints produce no packets.
- Historical published versions remain loadable and restorable.
