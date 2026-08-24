export type SourceType = 'hls' | 'http_stream' | 'rtsp'
export type SourceMode = 'unicast' | 'multicast'
export type DraftSection = 'hotel' | 'channels' | 'announcements' | 'vod'
export type VodCategory = 'movie' | 'tv_series' | 'variety' | 'animation' | 'short_drama'

export interface HotelDraft {
  id: string
  name: string
  logoAssetId: string | null
  welcomeMessage: string
  description: string
  phone: string
  address: string
  galleryAssetIds: string[]
}

export type HotelDraftPatch = Partial<Omit<HotelDraft, 'id'>>

export interface ChannelDraft {
  id: string
  number: number
  name: string
  slug: string
  logoAssetId: string | null
  sortOrder: number
  enabled: boolean
  sourceType: SourceType
  sourceUrl: string
  sourceUsername: string | null
  sourcePassword: string | null
  sourceHeaders: Record<string, string>
  sourceMode: SourceMode
  multicastAddress: string
  multicastPort: number | null
  mediaPath: string
}

export type ChannelCreate = Omit<ChannelDraft, 'id' | 'mediaPath'>
export type ChannelPatch = Partial<ChannelCreate>

export interface AnnouncementDraft {
  id: string
  title: string
  summary: string
  content: string
  startsAt: string
  endsAt: string
  sortOrder: number
  enabled: boolean
}

export type AnnouncementCreate = Omit<AnnouncementDraft, 'id'>
export type AnnouncementPatch = Partial<AnnouncementCreate>

export interface VodEpisodeDraft {
  id: string
  titleId: string
  episodeNumber: number
  name: string
  mediaUrl: string
  originalFilename: string
  contentType: string
  sizeBytes: number
  durationMs: number
  width: number
  height: number
  videoCodec: 'h264'
  audioCodec: 'aac'
  sortOrder: number
  enabled: boolean
  createdAt: string
  updatedAt: string
}

export interface VodTitleDraft {
  id: string
  title: string
  category: VodCategory
  coverAssetId: string | null
  introduction: string
  sortOrder: number
  enabled: boolean
  episodes: VodEpisodeDraft[]
  createdAt: string
  updatedAt: string
}

export type VodTitleCreate = Omit<VodTitleDraft, 'id' | 'episodes' | 'createdAt' | 'updatedAt'>
export type VodTitlePatch = Partial<VodTitleCreate>
export interface VodEpisodeCreate {
  episodeNumber: number
  name: string
  sortOrder: number
  enabled: boolean
}
export type VodEpisodePatch = Partial<VodEpisodeCreate>

export interface VodStorageUsage {
  usedBytes: number
  episodeCount: number
}

export interface RecordingTimeRange {
  start: string
  end: string
}

export interface RecordingOverview {
  state: 'normal' | 'warning' | 'paused' | 'offline' | 'error'
  retentionHours: number
  totalBytes: number | null
  usedBytes: number | null
  freeBytes: number | null
  pauseThresholdBytes: number | null
  estimatedWritableSeconds: number | null
  recorder: { state: string; lastError: string | null }
  alert: string | null
  serviceError: string | null
}

export interface RecordingChannelStatus {
  channelId: string
  number: number
  name: string
  recorderState: string
  earliest: string | null
  latest: string | null
  playableSeconds: number
  gapCount: number
  lastWrite: string | null
  ranges: RecordingTimeRange[]
  gaps: RecordingTimeRange[]
}

export interface RecordingChannelsResponse {
  items: RecordingChannelStatus[]
  serviceError: string | null
}

export interface RecordingPlaybackBlock {
  start: string
  durationSeconds: number
  url: string
}

export interface RecordingManifest {
  requestedStart: string
  actualStart: string
  latest: string
  blocks: RecordingPlaybackBlock[]
  nextAvailableStart: string | null
}

export interface RecordingCleanupRequest {
  channelIds?: string[]
  cutoff?: string
}

export interface RecordingCleanupResult {
  deletedCount: number
  skippedActiveCount: number
  reclaimedBytes: number
}

export type RecordingPreviewErrorCode =
  | 'RECORDER_UNAVAILABLE'
  | 'NO_RECORDING'
  | 'TIME_EXPIRED'
  | 'TIME_IN_FUTURE'
  | 'RECORDING_GAP'
  | 'CHANNEL_NOT_AVAILABLE'
  | 'INVALID_TIMESTAMP'

export class RecordingApiError extends Error {
  constructor(public readonly code: RecordingPreviewErrorCode, message: string) {
    super(message)
    this.name = 'RecordingApiError'
  }
}

export interface DraftSnapshot {
  hotel: HotelDraft
  channels: ChannelDraft[]
  announcements: AnnouncementDraft[]
  vodTitles: VodTitleDraft[]
  assets: Asset[]
}

export interface Asset {
  id: string
  storageKey: string
  originalFilename: string
  contentType: string
  sizeBytes: number
  contentUrl: string
}

export interface ProbeResult {
  videoCodec: string | null
  audioCodec: string | null
  width: number | null
  height: number | null
  frameRate: number | null
  bitrateBps: number | null
  compatible: boolean
  processingProfile: 'copy' | 'audio_transcode' | 'audio_resync' | null
  videoProfile: string | null
  videoLevel: number | null
  pixelFormat: string | null
  videoBitrateBps: number | null
  audioSampleRate: number | null
  audioChannels: number | null
  audioBitrateBps: number | null
  gopSeconds: number | null
  avOffsetMs: number | null
  timestampDiscontinuities: number
  decodeErrors: number
}

export interface PublishResult {
  id: string
  version: number
  createdAt: string
  jobId: string
}

export interface PublishedHotel extends Omit<HotelDraft, 'id'> {}

export interface PublishedChannel {
  id: string
  number: number
  name: string
  slug: string
  logoAssetId: string | null
  sortOrder: number
  mediaPath: string
}

export interface PublishedAnnouncement {
  id: string
  title: string
  summary: string
  content: string
  startsAt: string
  endsAt: string
  sortOrder: number
}

export interface PublishedVodEpisode {
  id: string
  episodeNumber: number
  name: string
  storageKey: string
  durationMs: number
  width: number
  height: number
  videoCodec: 'h264'
  audioCodec: 'aac'
  sortOrder: number
}

export interface PublishedVodTitle {
  id: string
  title: string
  category: VodCategory
  coverAssetId: string | null
  introduction: string
  sortOrder: number
  episodes: PublishedVodEpisode[]
}

export interface PublishedPayload {
  hotel: PublishedHotel | null
  channels: PublishedChannel[]
  announcements: PublishedAnnouncement[]
  vod: PublishedVodTitle[]
}

export interface PublishedVersion {
  id: string
  version: number
  createdAt: string
  publicPayload: PublishedPayload
}

export interface PublishJob {
  id: string
  status: string
  version: number | null
  message: string
  createdAt: string
}

export interface RuntimeLog {
  id: string
  level: string
  action: string
  actorAdminId: string | null
  channelId: string | null
  terminalId: string | null
  details: Record<string, unknown>
  createdAt: string
}

export interface RuntimeSummary {
  channels: {
    total: number
    running: number
    reconnecting: number
    error: number
  }
  paths: {
    total: number
    ready: number
  }
  rtspSessions: {
    total: number
    publishers: number
    readers: number
  }
  aggregateBitrateBps: number
  terminals: {
    total: number
    online: number
  }
  recentErrors: RuntimeLog[]
  generatedAt: string
}

export interface RuntimeStream {
  channelId: string
  number: number
  name: string
  mediaPath: string
  state: string
  retryCount: number
  lastError: string | null
  lastStartedAt: string | null
  pathReady: boolean
  publishers: number
  readers: number
  processingProfile: 'copy' | 'audio_transcode' | 'audio_resync' | null
  inputVideoCodec: string | null
  inputAudioCodec: string | null
  outputVideoCodec: string | null
  outputAudioCodec: string | null
  width: number | null
  height: number | null
  frameRate: number | null
  bitrateBps: number | null
  gopSeconds: number | null
  avOffsetMs: number | null
  hlsReady: boolean | null
  recentLog: string | null
}

export interface TerminalStatus {
  deviceId: string
  installationId: string
  ipAddress: string | null
  androidVersion: string | null
  appVersion: string | null
  currentChannelId: string | null
  configurationVersion: number | null
  lastSeenAt: string | null
  online: boolean
}

export interface RuntimeLogFilters {
  cursor?: string
  limit?: number
  level?: string
  channelId?: string
  terminalId?: string
  startsAt?: string
  endsAt?: string
}

export interface RuntimeLogPage {
  items: RuntimeLog[]
  nextCursor: string | null
}

export interface PublishHistoryEntry {
  id: string
  actorAdminId: string | null
  status: string
  version: number | null
  message: string
  createdAt: string
}
