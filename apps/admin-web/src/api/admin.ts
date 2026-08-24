import http from '@/api/http'
import { RecordingApiError } from '@/types/contracts'
import type {
  AnnouncementCreate,
  AnnouncementDraft,
  AnnouncementPatch,
  Asset,
  ChannelCreate,
  ChannelDraft,
  ChannelPatch,
  DraftSnapshot,
  HotelDraft,
  HotelDraftPatch,
  ProbeResult,
  PublishHistoryEntry,
  PublishJob,
  PublishedPayload,
  PublishedVersion,
  PublishResult,
  RuntimeLog,
  RuntimeLogFilters,
  RuntimeLogPage,
  RuntimeStream,
  RuntimeSummary,
  RecordingChannelsResponse,
  RecordingCleanupRequest,
  RecordingCleanupResult,
  RecordingManifest,
  RecordingOverview,
  RecordingPreviewErrorCode,
  TerminalStatus,
  VodEpisodeCreate,
  VodEpisodeDraft,
  VodEpisodePatch,
  VodStorageUsage,
  VodTitleCreate,
  VodTitleDraft,
  VodTitlePatch,
} from '@/types/contracts'

interface HotelApi {
  id: string
  name: string
  logo_asset_id: string | null
  welcome_message: string
  description: string
  phone: string
  address: string
  gallery_asset_ids: string[]
}

interface ChannelApi {
  id: string
  number: number
  name: string
  slug: string
  logo_asset_id: string | null
  sort_order: number
  enabled: boolean
  source_type: ChannelDraft['sourceType']
  source_url: string
  source_username: string | null
  source_password: string | null
  source_headers: Record<string, string>
  source_mode: ChannelDraft['sourceMode']
  multicast_address: string
  multicast_port: number | null
  media_path: string
}

interface AnnouncementApi {
  id: string
  title: string
  summary: string
  content: string
  starts_at: string
  ends_at: string
  sort_order: number
  enabled: boolean
}

interface AssetApi {
  id: string
  storage_key: string
  original_filename: string
  content_type: string
  size_bytes: number
}

interface VodEpisodeApi {
  id: string
  title_id: string
  episode_number: number
  name: string
  media_url: string
  original_filename: string
  content_type: string
  size_bytes: number
  duration_ms: number
  width: number
  height: number
  video_codec: 'h264'
  audio_codec: 'aac'
  sort_order: number
  enabled: boolean
  created_at: string
  updated_at: string
}

interface VodTitleApi {
  id: string
  title: string
  category: VodTitleDraft['category']
  cover_asset_id: string | null
  introduction: string
  sort_order: number
  enabled: boolean
  episodes: VodEpisodeApi[]
  created_at: string
  updated_at: string
}

interface ProbeApi {
  video_codec: string | null
  audio_codec: string | null
  width: number | null
  height: number | null
  frame_rate: number | null
  bitrate_bps: number | null
  compatible: boolean
  processing_profile: ProbeResult['processingProfile']
  video_profile: string | null
  video_level: number | null
  pixel_format: string | null
  video_bitrate_bps: number | null
  audio_sample_rate: number | null
  audio_channels: number | null
  audio_bitrate_bps: number | null
  gop_seconds: number | null
  av_offset_ms: number | null
  timestamp_discontinuities: number
  decode_errors: number
}

interface PublishResultApi {
  id: string
  version: number
  created_at: string
  job_id: string
}

interface PublishedHotelApi extends Omit<HotelApi, 'id'> {}

interface PublishedChannelApi {
  id: string
  number: number
  name: string
  slug: string
  logo_asset_id: string | null
  sort_order: number
  media_path: string
}

interface PublishedAnnouncementApi {
  id: string
  title: string
  summary: string
  content: string
  starts_at: string
  ends_at: string
  sort_order: number
}

interface PublishedPayloadApi {
  hotel: PublishedHotelApi | null
  channels: PublishedChannelApi[]
  announcements: PublishedAnnouncementApi[]
  vod?: Array<{
    id: string
    title: string
    category: VodTitleDraft['category']
    cover_asset_id: string | null
    introduction: string
    sort_order: number
    episodes: Array<{
      id: string
      episode_number: number
      name: string
      storage_key: string
      duration_ms: number
      width: number
      height: number
      video_codec: 'h264'
      audio_codec: 'aac'
      sort_order: number
    }>
  }>
}

interface PublishedVersionApi {
  id: string
  version: number
  created_at: string
  public_payload: PublishedPayloadApi
}

interface PublishJobApi {
  id: string
  status: string
  version: number | null
  message: string
  created_at: string
}

interface RuntimeLogApi {
  id: string
  level: string
  action: string
  actor_admin_id: string | null
  channel_id: string | null
  terminal_id: string | null
  details: Record<string, unknown>
  created_at: string
}

interface RuntimeSummaryApi {
  channels: RuntimeSummary['channels']
  paths: RuntimeSummary['paths']
  rtsp_sessions: RuntimeSummary['rtspSessions']
  aggregate_bitrate_bps: number
  terminals: RuntimeSummary['terminals']
  recent_errors: RuntimeLogApi[]
  generated_at: string
}

interface RuntimeStreamApi {
  channel_id: string
  number: number
  name: string
  media_path: string
  state: string
  retry_count: number
  last_error: string | null
  last_started_at: string | null
  path_ready: boolean
  publishers: number
  readers: number
  processing_profile: RuntimeStream['processingProfile']
  input_video_codec: string | null
  input_audio_codec: string | null
  output_video_codec: string | null
  output_audio_codec: string | null
  width: number | null
  height: number | null
  frame_rate: number | null
  bitrate_bps: number | null
  gop_seconds: number | null
  av_offset_ms: number | null
  hls_ready: boolean | null
  recent_log: string | null
}

interface TerminalStatusApi {
  device_id: string
  installation_id: string
  ip_address: string | null
  android_version: string | null
  app_version: string | null
  current_channel_id: string | null
  configuration_version: number | null
  last_seen_at: string | null
  online: boolean
}

interface RecordingTimeRangeApi { start: string; end: string }

interface RecordingOverviewApi {
  state: unknown
  retention_hours: number
  total_bytes: number | null
  used_bytes: number | null
  free_bytes: number | null
  pause_threshold_bytes: number | null
  estimated_writable_seconds: number | null
  recorder: { state: string; last_error: string | null }
  alert: string | null
  service_error: string | null
}

interface RecordingChannelApi {
  channel_id: string
  number: number
  name: string
  recorder_state: string
  earliest: string | null
  latest: string | null
  playable_seconds: number
  gap_count: number
  last_write: string | null
  ranges: RecordingTimeRangeApi[]
  gaps: RecordingTimeRangeApi[]
}

interface RecordingManifestApi {
  requested_start: string
  actual_start: string
  latest: string
  blocks: Array<{ start: string; duration_seconds: number; url: string }>
  next_available_start: string | null
}

interface RecordingCleanupResultApi {
  deleted_count: number
  skipped_active_count: number
  reclaimed_bytes: number
}

function mapHotel(value: HotelApi): HotelDraft {
  return {
    id: value.id,
    name: value.name,
    logoAssetId: value.logo_asset_id,
    welcomeMessage: value.welcome_message,
    description: value.description,
    phone: value.phone,
    address: value.address,
    galleryAssetIds: [...value.gallery_asset_ids],
  }
}

function mapChannel(value: ChannelApi): ChannelDraft {
  return {
    id: value.id,
    number: value.number,
    name: value.name,
    slug: value.slug,
    logoAssetId: value.logo_asset_id,
    sortOrder: value.sort_order,
    enabled: value.enabled,
    sourceType: value.source_type,
    sourceUrl: value.source_url,
    sourceUsername: value.source_username,
    sourcePassword: value.source_password,
    sourceHeaders: { ...value.source_headers },
    sourceMode: value.source_mode,
    multicastAddress: value.multicast_address,
    multicastPort: value.multicast_port,
    mediaPath: value.media_path,
  }
}

function mapAnnouncement(value: AnnouncementApi): AnnouncementDraft {
  return {
    id: value.id,
    title: value.title,
    summary: value.summary,
    content: value.content,
    startsAt: value.starts_at,
    endsAt: value.ends_at,
    sortOrder: value.sort_order,
    enabled: value.enabled,
  }
}

function mapAsset(value: AssetApi): Asset {
  return {
    id: value.id,
    storageKey: value.storage_key,
    originalFilename: value.original_filename,
    contentType: value.content_type,
    sizeBytes: value.size_bytes,
    contentUrl: `/api/v1/admin/assets/content/${encodeURIComponent(value.storage_key)}`,
  }
}

function mapVodEpisode(value: VodEpisodeApi): VodEpisodeDraft {
  return {
    id: value.id,
    titleId: value.title_id,
    episodeNumber: value.episode_number,
    name: value.name,
    mediaUrl: value.media_url,
    originalFilename: value.original_filename,
    contentType: value.content_type,
    sizeBytes: value.size_bytes,
    durationMs: value.duration_ms,
    width: value.width,
    height: value.height,
    videoCodec: value.video_codec,
    audioCodec: value.audio_codec,
    sortOrder: value.sort_order,
    enabled: value.enabled,
    createdAt: value.created_at,
    updatedAt: value.updated_at,
  }
}

function mapVodTitle(value: VodTitleApi): VodTitleDraft {
  return {
    id: value.id,
    title: value.title,
    category: value.category,
    coverAssetId: value.cover_asset_id,
    introduction: value.introduction,
    sortOrder: value.sort_order,
    enabled: value.enabled,
    episodes: value.episodes.map(mapVodEpisode),
    createdAt: value.created_at,
    updatedAt: value.updated_at,
  }
}

function mapRuntimeLog(value: RuntimeLogApi): RuntimeLog {
  return {
    id: value.id,
    level: value.level,
    action: value.action,
    actorAdminId: value.actor_admin_id,
    channelId: value.channel_id,
    terminalId: value.terminal_id,
    details: { ...value.details },
    createdAt: value.created_at,
  }
}

function mapRecordingOverview(value: RecordingOverviewApi): RecordingOverview {
  const state = isRecordingOverviewState(value.state) ? value.state : 'error'
  const hasUnknownState = state !== value.state
  return {
    state,
    retentionHours: value.retention_hours,
    totalBytes: value.total_bytes,
    usedBytes: value.used_bytes,
    freeBytes: value.free_bytes,
    pauseThresholdBytes: value.pause_threshold_bytes,
    estimatedWritableSeconds: value.estimated_writable_seconds,
    recorder: { state: value.recorder.state, lastError: value.recorder.last_error },
    alert: hasUnknownState ? '服务异常' : value.alert,
    serviceError: hasUnknownState ? value.service_error ?? '录像容量状态异常，已按服务异常处理' : value.service_error,
  }
}

function isRecordingOverviewState(value: unknown): value is RecordingOverview['state'] {
  return value === 'normal' || value === 'warning' || value === 'paused' || value === 'offline' || value === 'error'
}

function mapRecordingError(error: unknown): RecordingApiError {
  const detail = (error as { response?: { data?: { detail?: unknown } } }).response?.data?.detail
  if (detail && typeof detail === 'object' && 'code' in detail && 'message' in detail) {
    const code = (detail as { code?: unknown }).code
    const message = (detail as { message?: unknown }).message
    const knownCodes: RecordingPreviewErrorCode[] = [
      'RECORDER_UNAVAILABLE', 'NO_RECORDING', 'TIME_EXPIRED', 'TIME_IN_FUTURE',
      'RECORDING_GAP', 'CHANNEL_NOT_AVAILABLE', 'INVALID_TIMESTAMP',
    ]
    if (typeof code === 'string' && typeof message === 'string' && knownCodes.includes(code as RecordingPreviewErrorCode)) {
      return new RecordingApiError(code as RecordingPreviewErrorCode, message)
    }
  }
  return new RecordingApiError('RECORDER_UNAVAILABLE', '录像服务暂不可用')
}

function hotelPatch(value: HotelDraftPatch): Record<string, unknown> {
  return compact({
    name: value.name,
    logo_asset_id: value.logoAssetId,
    welcome_message: value.welcomeMessage,
    description: value.description,
    phone: value.phone,
    address: value.address,
    gallery_asset_ids: value.galleryAssetIds,
  })
}

function channelPayload(value: ChannelPatch): Record<string, unknown> {
  return compact({
    number: value.number,
    name: value.name,
    slug: value.slug,
    logo_asset_id: value.logoAssetId,
    sort_order: value.sortOrder,
    enabled: value.enabled,
    source_type: value.sourceType,
    source_url: value.sourceUrl,
    source_username: value.sourceUsername,
    source_password: value.sourcePassword,
    source_headers: value.sourceHeaders,
    source_mode: value.sourceMode,
    multicast_address: value.multicastAddress,
    multicast_port: value.multicastPort,
  })
}

function announcementPayload(value: AnnouncementPatch): Record<string, unknown> {
  return compact({
    title: value.title,
    summary: value.summary,
    content: value.content,
    starts_at: value.startsAt,
    ends_at: value.endsAt,
    sort_order: value.sortOrder,
    enabled: value.enabled,
  })
}

function vodTitlePayload(value: VodTitlePatch): Record<string, unknown> {
  return compact({
    title: value.title,
    category: value.category,
    cover_asset_id: value.coverAssetId,
    introduction: value.introduction,
    sort_order: value.sortOrder,
    enabled: value.enabled,
  })
}

function vodEpisodePayload(value: VodEpisodePatch): Record<string, unknown> {
  return compact({
    episode_number: value.episodeNumber,
    name: value.name,
    sort_order: value.sortOrder,
    enabled: value.enabled,
  })
}

function compact(value: Record<string, unknown>): Record<string, unknown> {
  return Object.fromEntries(Object.entries(value).filter(([, item]) => item !== undefined))
}

function mapPublishedPayload(value: PublishedPayloadApi): PublishedPayload {
  return {
    hotel: value.hotel === null ? null : {
      name: value.hotel.name,
      logoAssetId: value.hotel.logo_asset_id,
      welcomeMessage: value.hotel.welcome_message,
      description: value.hotel.description,
      phone: value.hotel.phone,
      address: value.hotel.address,
      galleryAssetIds: [...value.hotel.gallery_asset_ids],
    },
    channels: value.channels.map((channel) => ({
      id: channel.id,
      number: channel.number,
      name: channel.name,
      slug: channel.slug,
      logoAssetId: channel.logo_asset_id,
      sortOrder: channel.sort_order,
      mediaPath: channel.media_path,
    })),
    announcements: value.announcements.map((item) => ({
      id: item.id,
      title: item.title,
      summary: item.summary,
      content: item.content,
      startsAt: item.starts_at,
      endsAt: item.ends_at,
      sortOrder: item.sort_order,
    })),
    vod: (value.vod ?? []).map((title) => ({
      id: title.id,
      title: title.title,
      category: title.category,
      coverAssetId: title.cover_asset_id,
      introduction: title.introduction,
      sortOrder: title.sort_order,
      episodes: title.episodes.map((episode) => ({
        id: episode.id,
        episodeNumber: episode.episode_number,
        name: episode.name,
        storageKey: episode.storage_key,
        durationMs: episode.duration_ms,
        width: episode.width,
        height: episode.height,
        videoCodec: episode.video_codec,
        audioCodec: episode.audio_codec,
        sortOrder: episode.sort_order,
      })),
    })),
  }
}

async function getHotelDraft(): Promise<HotelDraft> {
  const { data } = await http.get<HotelApi>('/draft/hotel')
  return mapHotel(data)
}

async function listChannels(): Promise<ChannelDraft[]> {
  const { data } = await http.get<ChannelApi[]>('/draft/channels')
  return data.map(mapChannel)
}

async function listAnnouncements(): Promise<AnnouncementDraft[]> {
  const { data } = await http.get<AnnouncementApi[]>('/draft/announcements')
  return data.map(mapAnnouncement)
}

async function listVodTitles(): Promise<VodTitleDraft[]> {
  const { data } = await http.get<VodTitleApi[]>('/draft/vod/titles')
  return data.map(mapVodTitle)
}

async function updateHotel(value: HotelDraftPatch): Promise<HotelDraft> {
  const { data } = await http.patch<HotelApi>('/draft/hotel', hotelPatch(value))
  return mapHotel(data)
}

async function listRuntimeLogs(filters: RuntimeLogFilters = {}): Promise<RuntimeLogPage> {
  const params = compact({
    cursor: filters.cursor,
    limit: filters.limit,
    level: filters.level,
    channel_id: filters.channelId,
    terminal_id: filters.terminalId,
    starts_at: filters.startsAt,
    ends_at: filters.endsAt,
  })
  const { data } = await http.get<{ items: RuntimeLogApi[]; next_cursor: string | null }>(
    '/runtime/logs',
    { params },
  )
  return { items: data.items.map(mapRuntimeLog), nextCursor: data.next_cursor }
}

export const adminApi = {
  async getDraft(): Promise<DraftSnapshot> {
    const [hotel, channels, announcements, vodTitles] = await Promise.all([
      getHotelDraft(),
      listChannels(),
      listAnnouncements(),
      listVodTitles(),
    ])
    return { hotel, channels, announcements, vodTitles, assets: [] }
  },

  getHotel: getHotelDraft,
  getHotelDraft,
  listChannels,
  listAnnouncements,
  listVodTitles,
  updateHotel,

  async getRecordingOverview(): Promise<RecordingOverview> {
    const { data } = await http.get<RecordingOverviewApi>('/recordings/overview')
    return mapRecordingOverview(data)
  },

  async listRecordingChannels(): Promise<RecordingChannelsResponse> {
    const { data } = await http.get<{ items: RecordingChannelApi[]; service_error: string | null }>('/recordings/channels')
    return {
      items: data.items.map((item) => ({
        channelId: item.channel_id,
        number: item.number,
        name: item.name,
        recorderState: item.recorder_state,
        earliest: item.earliest,
        latest: item.latest,
        playableSeconds: item.playable_seconds,
        gapCount: item.gap_count,
        lastWrite: item.last_write,
        ranges: item.ranges.map((range) => ({ start: range.start, end: range.end })),
        gaps: item.gaps.map((gap) => ({ start: gap.start, end: gap.end })),
      })),
      serviceError: data.service_error,
    }
  },

  async getRecordingManifest(channelId: string, start: string): Promise<RecordingManifest> {
    try {
      const { data } = await http.get<RecordingManifestApi>(`/recordings/channels/${channelId}/manifest`, {
        params: { start },
      })
      return {
        requestedStart: data.requested_start,
        actualStart: data.actual_start,
        latest: data.latest,
        blocks: data.blocks.map((block) => ({
          start: block.start,
          durationSeconds: block.duration_seconds,
          url: block.url,
        })),
        nextAvailableStart: data.next_available_start,
      }
    } catch (error) {
      throw mapRecordingError(error)
    }
  },

  async cleanupRecordings(value: RecordingCleanupRequest): Promise<RecordingCleanupResult> {
    const { data } = await http.post<RecordingCleanupResultApi>('/recordings/cleanup', compact({
      channel_ids: value.channelIds,
      cutoff: value.cutoff,
    }))
    return {
      deletedCount: data.deleted_count,
      skippedActiveCount: data.skipped_active_count,
      reclaimedBytes: data.reclaimed_bytes,
    }
  },

  async updateHotelDraft(value: HotelDraftPatch): Promise<HotelDraft> {
    return updateHotel(value)
  },

  async getChannel(channelId: string): Promise<ChannelDraft> {
    const { data } = await http.get<ChannelApi>(`/draft/channels/${channelId}`)
    return mapChannel(data)
  },

  async createChannel(value: ChannelCreate): Promise<ChannelDraft> {
    const { data } = await http.post<ChannelApi>('/draft/channels', channelPayload(value))
    return mapChannel(data)
  },

  async updateChannel(channelId: string, value: ChannelPatch): Promise<ChannelDraft> {
    const { data } = await http.patch<ChannelApi>(
      `/draft/channels/${channelId}`,
      channelPayload(value),
    )
    return mapChannel(data)
  },

  async deleteChannel(channelId: string): Promise<void> {
    await http.delete(`/draft/channels/${channelId}`)
  },

  async probeChannel(channelId: string): Promise<ProbeResult> {
    const { data } = await http.post<ProbeApi>(`/draft/channels/${channelId}/probe`)
    return {
      videoCodec: data.video_codec,
      audioCodec: data.audio_codec,
      width: data.width,
      height: data.height,
      frameRate: data.frame_rate,
      bitrateBps: data.bitrate_bps,
      compatible: data.compatible,
      processingProfile: data.processing_profile,
      videoProfile: data.video_profile,
      videoLevel: data.video_level,
      pixelFormat: data.pixel_format,
      videoBitrateBps: data.video_bitrate_bps,
      audioSampleRate: data.audio_sample_rate,
      audioChannels: data.audio_channels,
      audioBitrateBps: data.audio_bitrate_bps,
      gopSeconds: data.gop_seconds,
      avOffsetMs: data.av_offset_ms,
      timestampDiscontinuities: data.timestamp_discontinuities,
      decodeErrors: data.decode_errors,
    }
  },

  async getAnnouncement(announcementId: string): Promise<AnnouncementDraft> {
    const { data } = await http.get<AnnouncementApi>(`/draft/announcements/${announcementId}`)
    return mapAnnouncement(data)
  },

  async createAnnouncement(value: AnnouncementCreate): Promise<AnnouncementDraft> {
    const { data } = await http.post<AnnouncementApi>(
      '/draft/announcements',
      announcementPayload(value),
    )
    return mapAnnouncement(data)
  },

  async updateAnnouncement(
    announcementId: string,
    value: AnnouncementPatch,
  ): Promise<AnnouncementDraft> {
    const { data } = await http.patch<AnnouncementApi>(
      `/draft/announcements/${announcementId}`,
      announcementPayload(value),
    )
    return mapAnnouncement(data)
  },

  async deleteAnnouncement(announcementId: string): Promise<void> {
    await http.delete(`/draft/announcements/${announcementId}`)
  },

  async createVodTitle(value: VodTitleCreate): Promise<VodTitleDraft> {
    const { data } = await http.post<VodTitleApi>('/draft/vod/titles', vodTitlePayload(value))
    return mapVodTitle(data)
  },

  async updateVodTitle(titleId: string, value: VodTitlePatch): Promise<VodTitleDraft> {
    const { data } = await http.patch<VodTitleApi>(
      `/draft/vod/titles/${titleId}`,
      vodTitlePayload(value),
    )
    return mapVodTitle(data)
  },

  async deleteVodTitle(titleId: string): Promise<void> {
    await http.delete(`/draft/vod/titles/${titleId}`)
  },

  async uploadVodEpisode(
    titleId: string,
    file: File,
    value: VodEpisodeCreate,
    onProgress?: (percent: number) => void,
  ): Promise<VodEpisodeDraft> {
    const payload = new FormData()
    payload.append('file', file)
    payload.append('episode_number', String(value.episodeNumber))
    payload.append('name', value.name)
    payload.append('sort_order', String(value.sortOrder))
    payload.append('enabled', String(value.enabled))
    const { data } = await http.post<VodEpisodeApi>(
      `/draft/vod/titles/${titleId}/episodes`,
      payload,
      {
        onUploadProgress(event) {
          if (event.total && onProgress) {
            onProgress(Math.round(event.loaded * 100 / event.total))
          }
        },
      },
    )
    return mapVodEpisode(data)
  },

  async updateVodEpisode(episodeId: string, value: VodEpisodePatch): Promise<VodEpisodeDraft> {
    const { data } = await http.patch<VodEpisodeApi>(
      `/draft/vod/episodes/${episodeId}`,
      vodEpisodePayload(value),
    )
    return mapVodEpisode(data)
  },

  async deleteVodEpisode(episodeId: string): Promise<void> {
    await http.delete(`/draft/vod/episodes/${episodeId}`)
  },

  async getVodStorageUsage(): Promise<VodStorageUsage> {
    const { data } = await http.get<{ used_bytes: number; episode_count: number }>(
      '/draft/vod/storage',
    )
    return { usedBytes: data.used_bytes, episodeCount: data.episode_count }
  },

  async listAssets(): Promise<Asset[]> {
    const { data } = await http.get<AssetApi[]>('/assets')
    return data.map(mapAsset)
  },

  async getAsset(assetId: string): Promise<Asset> {
    const { data } = await http.get<AssetApi>(`/assets/${assetId}`)
    return mapAsset(data)
  },

  async uploadAsset(file: File): Promise<Asset> {
    const payload = new FormData()
    payload.append('file', file)
    const { data } = await http.post<AssetApi>('/assets', payload)
    return mapAsset(data)
  },

  async deleteAsset(assetId: string): Promise<void> {
    await http.delete(`/assets/${assetId}`)
  },

  assetContentUrl(storageKey: string): string {
    return `/api/v1/admin/assets/content/${encodeURIComponent(storageKey)}`
  },

  async publish(): Promise<PublishResult> {
    const { data } = await http.post<PublishResultApi>('/publish', undefined, { timeout: 120_000 })
    return { id: data.id, version: data.version, createdAt: data.created_at, jobId: data.job_id }
  },

  async getCurrentPublishedVersion(): Promise<PublishedVersion> {
    const { data } = await http.get<PublishedVersionApi>('/publish/current')
    return {
      id: data.id,
      version: data.version,
      createdAt: data.created_at,
      publicPayload: mapPublishedPayload(data.public_payload),
    }
  },

  async getPublishJob(jobId: string): Promise<PublishJob> {
    const { data } = await http.get<PublishJobApi>(`/publish/jobs/${jobId}`)
    return {
      id: data.id,
      status: data.status,
      version: data.version,
      message: data.message,
      createdAt: data.created_at,
    }
  },

  async getRuntimeSummary(): Promise<RuntimeSummary> {
    const { data } = await http.get<RuntimeSummaryApi>('/runtime/summary')
    return {
      channels: { ...data.channels },
      paths: { ...data.paths },
      rtspSessions: { ...data.rtsp_sessions },
      aggregateBitrateBps: data.aggregate_bitrate_bps,
      terminals: { ...data.terminals },
      recentErrors: data.recent_errors.map(mapRuntimeLog),
      generatedAt: data.generated_at,
    }
  },

  async listRuntimeStreams(): Promise<RuntimeStream[]> {
    const { data } = await http.get<RuntimeStreamApi[]>('/runtime/streams')
    return data.map((item) => ({
      channelId: item.channel_id,
      number: item.number,
      name: item.name,
      mediaPath: item.media_path,
      state: item.state,
      retryCount: item.retry_count,
      lastError: item.last_error,
      lastStartedAt: item.last_started_at,
      pathReady: item.path_ready,
      publishers: item.publishers,
      readers: item.readers,
      processingProfile: item.processing_profile,
      inputVideoCodec: item.input_video_codec,
      inputAudioCodec: item.input_audio_codec,
      outputVideoCodec: item.output_video_codec,
      outputAudioCodec: item.output_audio_codec,
      width: item.width,
      height: item.height,
      frameRate: item.frame_rate,
      bitrateBps: item.bitrate_bps,
      gopSeconds: item.gop_seconds,
      avOffsetMs: item.av_offset_ms,
      hlsReady: item.hls_ready,
      recentLog: item.recent_log,
    }))
  },

  async listTerminals(): Promise<TerminalStatus[]> {
    const { data } = await http.get<TerminalStatusApi[]>('/runtime/terminals')
    return data.map((item) => ({
      deviceId: item.device_id,
      installationId: item.installation_id,
      ipAddress: item.ip_address,
      androidVersion: item.android_version,
      appVersion: item.app_version,
      currentChannelId: item.current_channel_id,
      configurationVersion: item.configuration_version,
      lastSeenAt: item.last_seen_at,
      online: item.online,
    }))
  },

  listRuntimeLogs,

  async listPublishHistory(): Promise<PublishHistoryEntry[]> {
    const page = await listRuntimeLogs({ limit: 200 })
    return page.items
      .filter((item) => item.action === '发布成功' || item.action === '发布失败')
      .map((item) => ({
        id: item.id,
        actorAdminId: item.actorAdminId,
        status: typeof item.details.status === 'string' ? item.details.status : 'unknown',
        version: typeof item.details.version === 'number' ? item.details.version : null,
        message: typeof item.details.message === 'string' ? item.details.message : '',
        createdAt: item.createdAt,
      }))
  },
}
