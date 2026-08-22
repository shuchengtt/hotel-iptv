# Local Video-on-Demand Design

## 1. Purpose

Add locally hosted video-on-demand management to the single-hotel IPTV system. An administrator uploads compatible MP4 files through the web management application, organizes them as movies or episodic programs, publishes the resulting catalog through the existing unified publication workflow, and plays the files from both Android TV clients over the hotel LAN.

The media server remains the only network origin used during playback. Android TV devices do not fetch the five demonstration videos or later hotel-provided media from Internet sources.

## 2. Approved Scope

The first release includes:

- Five fixed categories: movie, TV series, variety, animation, and short drama.
- A title-and-episode model. A movie is a title with normally one episode; all other categories may contain multiple episodes.
- Browser uploads of MP4 files up to 4 GB per episode.
- H.264 video and AAC audio validation with FFprobe.
- Local Docker volume storage and direct Nginx HTTP Range delivery.
- Draft editing followed by the existing unified publication action.
- Catalog, details, episode selection, playback controls, and local resume history on Android TV.
- Equivalent core behavior in the modern Android application and the Android 4.4 compatibility application.
- Five locally downloaded, publicly reusable demonstration videos, one per category.

The first release excludes transcoding, DRM, external streaming URLs, bulk episode upload, cross-device playback history, automatic disk cleanup, quotas, and Internet playback from terminals.

## 3. Architecture

### 3.1 Components

- Admin web: manages titles, episodes, covers, upload progress, preview, activation state, and publication readiness.
- API: owns metadata, streams uploads to temporary storage, invokes FFprobe, moves accepted files atomically, validates publication, and projects VOD data into terminal configuration.
- PostgreSQL: stores draft title and episode records plus immutable published snapshots.
- `vod_data` Docker volume: stores temporary uploads and accepted media files.
- Nginx: mounts accepted media read-only and serves `/vod-media/` with byte-range support.
- Android clients: browse the published VOD catalog and play Nginx media URLs with ExoPlayer.

The API never proxies completed video bytes. This prevents Python worker occupancy and memory pressure from scaling with terminal playback sessions.

### 3.2 Storage Layout

The API mounts `vod_data` read-write at `/data/vod`; Nginx mounts it read-only. Accepted media files are stored below an internal media directory using UUID-based storage names. Temporary uploads use a separate directory on the same volume so a successful validation can be finalized with an atomic rename.

Client-supplied filenames are metadata only. They never determine a filesystem path or public URL. Nginx directory listing is disabled.

## 4. Data Model

### 4.1 VOD Title

`vod_titles` contains:

- Stable ID.
- Display title.
- Category enum: `movie`, `tv_series`, `variety`, `animation`, or `short_drama`.
- Optional cover asset ID referencing the existing image asset store.
- Plain-text introduction.
- Sort order.
- Enabled state.
- Created and updated timestamps.

Title names need not be globally unique. Sort order, then title ID, provides deterministic terminal ordering.

### 4.2 VOD Episode

`vod_episodes` contains:

- Stable ID and owning title ID.
- Positive episode number unique within the title.
- Episode display name.
- UUID storage key and original filename.
- Fixed content type `video/mp4`.
- File size in bytes.
- Duration in milliseconds.
- Width and height.
- Video and audio codec metadata.
- Sort order and enabled state.
- Created and updated timestamps.

Only validated, atomically finalized files receive an episode record. Enabled titles must have at least one enabled episode before publication.

### 4.3 Deletion Safety

A title or episode referenced by the current published configuration cannot be physically deleted. The administrator first disables it, publishes a new configuration, and then deletes it. Deletion removes both metadata and the accepted file only after the current publication no longer references it.

Publication history remains an audit record, not a rollback mechanism. Automatic orphan-file cleanup is outside this release.

## 5. Upload and Validation

### 5.1 Upload Flow

1. The admin creates or edits a title and opens episode management.
2. The browser sends the episode metadata and one file while reporting upload progress.
3. The API writes the request body incrementally to a temporary file and enforces the 4 GB limit during streaming.
4. The API invokes FFprobe with a bounded timeout and parses structured JSON output.
5. Validation requires an MP4-compatible container, exactly supported H.264 video, and at least one AAC audio stream.
6. On success, the API atomically renames the file to its UUID storage name and creates the episode record in one coordinated operation.
7. On failure, the API removes the temporary file and returns a stable, readable validation error.

The implementation must not call an unbounded whole-file read. Interrupted requests, process errors, duplicate episode numbers, and database failures all clean up temporary or newly finalized files as appropriate.

### 5.2 Fast Start

An already compatible MP4 may be remuxed with FFmpeg using stream copy and `-movflags +faststart` when its metadata placement is unsuitable for network startup. This operation does not decode or re-encode media. A file requiring codec conversion is rejected rather than transcoded.

## 6. Admin Web Experience

### 6.1 Catalog

Add a `本地资源` navigation item. Its table shows cover, title, category, episode count, total duration, enabled state, update time, and actions for edit, episode management, preview, and delete.

Filters include category, enabled state, and title search. Draft changes use the same unpublished-change indicator as the existing hotel, channel, and announcement modules.

### 6.2 Title and Episode Editing

The title editor manages title, category, cover, introduction, sort order, and enabled state. Episode management supports one-at-a-time upload, episode number and name editing, ordering, enabling, preview, and deletion.

After upload, the UI displays file size, duration, resolution, and detected codecs. It reports upload, network, size, container, codec, and server validation failures separately. The page remains usable while an upload is in progress and prevents accidental duplicate submission.

### 6.3 Preview and Capacity

Preview uses the same Nginx media URL and browser-native controls that terminals consume. The UI also displays total accepted VOD storage usage. The first release does not enforce a configurable quota.

## 7. Publication and Terminal Contract

VOD editing follows draft semantics. It is not visible to terminals until the administrator invokes the existing unified publication action. Hotel information, channels, announcements, and VOD are validated and serialized into one new published version.

The terminal configuration gains a `vod` collection containing only enabled titles with at least one enabled episode. Each item contains presentation metadata and episodes with stable IDs, order, duration, resolution, and a server-generated local HTTP media URL. Filesystem paths, original upload paths, and temporary state are never published.

Publication preflight rejects enabled titles without playable episodes and missing accepted media files. A successful publication triggers the existing active terminal push notification so clients refresh the complete configuration. Offline clients continue using their last valid published configuration.

## 8. Android TV Experience

### 8.1 Navigation

The existing `电影播放` home tile opens the VOD catalog instead of the development dialog. The catalog offers five top-level category tabs and horizontally browsable poster rows. DPAD focus is deterministic, visible, and restored when returning from details or playback.

Selecting a title opens a details view with cover, title, category, introduction, a play-or-resume action, and an episode selector for multi-episode content. Empty categories show a concise empty state without trapping focus.

### 8.2 Playback

The VOD player supports:

- Play and pause.
- Rewind and fast-forward.
- Seekable progress and current/total time.
- Previous and next episode.
- In-player episode selection.
- Automatic next-episode playback.
- Retry and return actions for playback failures.

The player requests the local MP4 over HTTP Range and does not download the complete file before playback. Replacing an episode stops and releases the previous media item immediately.

### 8.3 Resume History

Resume progress is local to each terminal. It is saved periodically and immediately on pause, episode change, backgrounding, and normal exit. A position within approximately two minutes of the end is treated as completed, and the next playback starts from the beginning.

History keys use stable title and episode IDs. Publishing metadata edits does not lose resume state. Deleted items may leave small stale local entries; bounded pruning can remove entries not present in the current catalog.

### 8.4 Client Compatibility

The modern Kotlin/Compose application uses its existing Media3/ExoPlayer stack. The API 19 Java compatibility application implements the same catalog, details, episode selection, basic controls, and resume behavior with ExoPlayer 2.18.7 and platform Views.

Both clients remain landscape-first and remote-control-first. The legacy client reduces animation and visual effects where necessary but retains all approved VOD functions.

## 9. Demonstration Content

Five publicly reusable or public-domain source videos are selected, one per category. Every source must have a verifiable usage basis and a direct downloadable asset. The selected files are downloaded once to the local server, checked for completeness, validated with FFprobe, and stored in `vod_data`.

Only sources already compatible with H.264/AAC MP4, or compatible after stream-copy fast-start remuxing, are accepted. Incompatible candidates are replaced rather than transcoded. The final delivery records each source page, license or public-domain basis, downloaded filename, checksum, and resulting local title.

The five records are created as enabled draft content and included in a unified publication so both Android applications can play them without Internet access.

## 10. Security and Failure Handling

- Only the single authenticated administrator can mutate titles, episodes, or files.
- Upload extension, declared MIME type, detected container, and codecs are all checked.
- Storage keys are server-generated and path traversal is rejected at both API and Nginx boundaries.
- Media URLs use opaque UUID names. The approved hotel LAN deployment does not require per-terminal media authorization.
- FFprobe and FFmpeg execution uses fixed binaries and argument arrays, never shell-concatenated user input.
- Temporary files are removed after rejection, interruption, timeout, and failed database finalization.
- Missing files block publication and produce a visible admin error.
- Playback errors preserve navigation and expose retry without leaking terminal credentials.

## 11. Deployment

Docker Compose adds a persistent `vod_data` volume, mounts it read-write into the API and read-only into Nginx, and configures `VOD_DIR=/data/vod`. The API image supplies FFprobe and FFmpeg. Nginx exposes `/vod-media/` with static MP4 delivery, range requests, no directory index, and suitable content headers.

A database migration adds VOD tables and constraints. Deployment preserves all existing PostgreSQL, asset, channel, and published configuration data.

Both Android artifacts are rebuilt:

- Modern debug APK from the existing `app` module.
- API 19-compatible debug APK from the existing `legacy-app` module with v1 signing support.

## 12. Verification and Acceptance

### 12.1 Automated Verification

- API tests for streaming size enforcement, format and codec validation, cleanup, CRUD, deletion protection, publication preflight, terminal projection, and media URL generation.
- Admin unit/component tests for catalog operations, upload states, validation feedback, preview, and publication indicators.
- Nginx checks for full responses, valid byte ranges, missing files, path traversal, and disabled directory access.
- Modern Android tests for configuration parsing, category navigation, playback commands, next-episode behavior, and resume policy.
- Legacy Android tests for equivalent JSON parsing, DPAD decisions, playback state, and resume policy.
- Regression tests for hotel, channel, announcement, terminal, and unified publication behavior.

### 12.2 Runtime Acceptance

1. Upload a valid MP4 without API memory growing with the complete file size.
2. Reject oversized, non-MP4, non-H.264, and missing/non-AAC-audio files with readable errors and no retained temporary files.
3. Manage one title in each approved category and publish all five through unified publication.
4. Confirm Nginx returns `206 Partial Content` for a valid range request.
5. Browse, open, and play all five items on the modern Android client.
6. Repeat catalog and playback checks on the Android 4.4 set-top box.
7. Verify pause, seek, rewind, fast-forward, episode switching, automatic next episode, and local resume.
8. Verify an item referenced by the current published version cannot be deleted.
9. Disconnect Internet access and confirm already downloaded demonstration media still plays over the hotel LAN.
10. Confirm existing live TV, hotel introduction, and announcement workflows still operate.

The feature is accepted only when all terminal playback traffic for stored media is served by the local Nginx endpoint and both Android application variants complete the core playback workflow.
