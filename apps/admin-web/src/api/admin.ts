import http from '@/api/http'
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
  TerminalStatus,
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

interface ProbeApi {
  video_codec: string | null
  audio_codec: string | null
  width: number | null
  height: number | null
  frame_rate: number | null
  bitrate_bps: number | null
  compatible: boolean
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
    const [hotel, channels, announcements] = await Promise.all([
      getHotelDraft(),
      listChannels(),
      listAnnouncements(),
    ])
    return { hotel, channels, announcements, assets: [] }
  },

  getHotel: getHotelDraft,
  getHotelDraft,
  listChannels,
  listAnnouncements,
  updateHotel,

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
