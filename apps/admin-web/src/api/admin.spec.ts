import { beforeEach, describe, expect, it, vi } from 'vitest'

const httpMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  patch: vi.fn(),
  delete: vi.fn(),
}))

vi.mock('@/api/http', () => ({ default: httpMock }))

import { adminApi } from '@/api/admin'

const hotelApi = {
  id: 'hotel-1',
  name: '演示酒店',
  logo_asset_id: 'asset-1',
  welcome_message: '欢迎入住',
  description: '酒店介绍',
  phone: '010-12345678',
  address: '北京市',
  gallery_asset_ids: ['asset-2'],
}

const channelApi = {
  id: 'channel-1',
  number: 1,
  name: 'CCTV-1 综合',
  slug: 'cctv1',
  logo_asset_id: null,
  sort_order: 0,
  enabled: true,
  source_type: 'rtsp',
  source_url: 'rtsp://example/live',
  source_username: 'viewer',
  source_password: '********',
  source_headers: { Authorization: '********' },
  source_mode: 'multicast',
  multicast_address: '239.3.1.129',
  multicast_port: 8008,
  media_path: '/live/cctv1',
}

const announcementApi = {
  id: 'announcement-1',
  title: '通知',
  summary: '摘要',
  content: '正文',
  starts_at: '2026-08-13T08:00:00+08:00',
  ends_at: '2026-08-14T08:00:00+08:00',
  sort_order: 1,
  enabled: true,
}

const vodEpisodeApi = {
  id: 'episode-1',
  title_id: 'vod-title-1',
  episode_number: 1,
  name: '第一集',
  media_url: '/vod-media/episode-1.mp4',
  original_filename: 'episode-1.mp4',
  content_type: 'video/mp4',
  size_bytes: 1024,
  duration_ms: 120_000,
  width: 1920,
  height: 1080,
  video_codec: 'h264',
  audio_codec: 'aac',
  sort_order: 10,
  enabled: true,
  created_at: '2026-08-22T10:00:00+08:00',
  updated_at: '2026-08-22T10:00:00+08:00',
}

const vodTitleApi = {
  id: 'vod-title-1',
  title: '演示电影',
  category: 'movie',
  cover_asset_id: 'asset-1',
  introduction: '本地演示内容',
  sort_order: 1,
  enabled: true,
  episodes: [vodEpisodeApi],
  created_at: '2026-08-22T10:00:00+08:00',
  updated_at: '2026-08-22T10:00:00+08:00',
}

beforeEach(() => {
  vi.clearAllMocks()
})

describe('adminApi 草稿与资源契约', () => {
  it('聚合加载四个实际草稿端点并转换为 camelCase', async () => {
    httpMock.get
      .mockResolvedValueOnce({ data: hotelApi })
      .mockResolvedValueOnce({ data: [channelApi] })
      .mockResolvedValueOnce({ data: [announcementApi] })
      .mockResolvedValueOnce({ data: [vodTitleApi] })

    const draft = await adminApi.getDraft()

    expect(httpMock.get.mock.calls.map(([url]) => url)).toEqual([
      '/draft/hotel',
      '/draft/channels',
      '/draft/announcements',
      '/draft/vod/titles',
    ])
    expect(draft.hotel.welcomeMessage).toBe('欢迎入住')
    expect(draft.channels[0]).toMatchObject({
      logoAssetId: null,
      sourceType: 'rtsp',
      sourceUrl: 'rtsp://example/live',
      sourceHeaders: { Authorization: '********' },
      sourceMode: 'multicast',
      multicastAddress: '239.3.1.129',
      multicastPort: 8008,
      mediaPath: '/live/cctv1',
    })
    expect(draft.announcements[0]).toMatchObject({
      content: '正文',
      startsAt: '2026-08-13T08:00:00+08:00',
      sortOrder: 1,
    })
    expect(draft.channels[0]).not.toHaveProperty('source_url')
    expect(draft.vodTitles[0]?.episodes[0]).toMatchObject({
      episodeNumber: 1,
      mediaUrl: '/vod-media/episode-1.mp4',
      originalFilename: 'episode-1.mp4',
      sizeBytes: 1024,
      durationMs: 120_000,
      videoCodec: 'h264',
      audioCodec: 'aac',
    })
  })

  it('映射点播 CRUD、存储统计和上传进度', async () => {
    httpMock.get
      .mockResolvedValueOnce({ data: [vodTitleApi] })
      .mockResolvedValueOnce({ data: { used_bytes: 4096, episode_count: 2 } })
    httpMock.post
      .mockResolvedValueOnce({ data: vodTitleApi })
      .mockImplementationOnce((_url, _payload, config) => {
        config.onUploadProgress({ loaded: 50, total: 100 })
        return Promise.resolve({ data: vodEpisodeApi })
      })
    httpMock.patch
      .mockResolvedValueOnce({ data: vodTitleApi })
      .mockResolvedValueOnce({ data: vodEpisodeApi })
    httpMock.delete.mockResolvedValue({ data: undefined })
    const progress = vi.fn()
    const file = new File(['video'], 'episode.mp4', { type: 'video/mp4' })

    const listed = await adminApi.listVodTitles()
    await adminApi.createVodTitle({
      title: '演示电影', category: 'movie', coverAssetId: null,
      introduction: '', sortOrder: 1, enabled: false,
    })
    await adminApi.updateVodTitle('vod-title-1', { enabled: true })
    const uploaded = await adminApi.uploadVodEpisode('vod-title-1', file, {
      episodeNumber: 2, name: '第二集', sortOrder: 20, enabled: true,
    }, progress)
    await adminApi.updateVodEpisode('episode-1', { episodeNumber: 3, sortOrder: 30 })
    await adminApi.deleteVodEpisode('episode-1')
    await adminApi.deleteVodTitle('vod-title-1')
    const storage = await adminApi.getVodStorageUsage()

    expect(listed[0]?.coverAssetId).toBe('asset-1')
    expect(httpMock.post).toHaveBeenNthCalledWith(1, '/draft/vod/titles', {
      title: '演示电影', category: 'movie', cover_asset_id: null,
      introduction: '', sort_order: 1, enabled: false,
    })
    const postedForm = httpMock.post.mock.calls[1]?.[1] as FormData
    expect(postedForm.get('file')).toBe(file)
    expect(postedForm.get('episode_number')).toBe('2')
    expect(postedForm.get('name')).toBe('第二集')
    expect(postedForm.get('sort_order')).toBe('20')
    expect(postedForm.get('enabled')).toBe('true')
    expect(progress).toHaveBeenCalledWith(50)
    expect(uploaded.titleId).toBe('vod-title-1')
    expect(httpMock.patch).toHaveBeenCalledWith('/draft/vod/episodes/episode-1', {
      episode_number: 3, sort_order: 30,
    })
    expect(storage).toEqual({ usedBytes: 4096, episodeCount: 2 })
  })

  it('覆盖 hotel、channels、announcements 的 CRUD 与 probe 路径和请求映射', async () => {
    httpMock.patch.mockResolvedValue({ data: hotelApi })
    httpMock.post
      .mockResolvedValueOnce({ data: channelApi })
      .mockResolvedValueOnce({ data: announcementApi })
      .mockResolvedValueOnce({
        data: {
          video_codec: 'h264',
          audio_codec: 'aac',
          width: 1920,
          height: 1080,
          frame_rate: 25,
          bitrate_bps: 4_000_000,
          compatible: true,
          processing_profile: 'audio_resync',
          video_profile: 'High',
          video_level: 41,
          pixel_format: 'yuv420p',
          video_bitrate_bps: 4_000_000,
          audio_sample_rate: 48_000,
          audio_channels: 2,
          audio_bitrate_bps: 128_000,
          gop_seconds: 2.4,
          av_offset_ms: 140,
          timestamp_discontinuities: 0,
          decode_errors: 0,
        },
      })
    httpMock.get
      .mockResolvedValueOnce({ data: channelApi })
      .mockResolvedValueOnce({ data: announcementApi })
    httpMock.delete.mockResolvedValue({ data: undefined })

    await adminApi.updateHotelDraft({ welcomeMessage: '新欢迎词', galleryAssetIds: [] })
    await adminApi.createChannel({
      number: 1,
      name: 'CCTV-1 综合',
      slug: 'cctv1',
      logoAssetId: null,
      sortOrder: 0,
      enabled: true,
      sourceType: 'rtsp',
      sourceUrl: 'rtsp://user:pass@example/live',
      sourceUsername: 'user',
      sourcePassword: 'pass',
      sourceHeaders: { Authorization: 'secret' },
      sourceMode: 'unicast',
      multicastAddress: '239.3.1.129',
      multicastPort: 8008,
    })
    await adminApi.getChannel('channel-1')
    await adminApi.updateChannel('channel-1', {
      sortOrder: 2,
      sourceMode: 'multicast',
      multicastAddress: '239.3.1.129',
      multicastPort: 8008,
    })
    await adminApi.deleteChannel('channel-1')
    await adminApi.createAnnouncement({
      title: '通知',
      summary: '摘要',
      content: '正文',
      startsAt: '2026-08-13T08:00:00+08:00',
      endsAt: '2026-08-14T08:00:00+08:00',
      sortOrder: 1,
      enabled: true,
    })
    await adminApi.getAnnouncement('announcement-1')
    await adminApi.updateAnnouncement('announcement-1', { startsAt: '2026-08-15T08:00:00+08:00' })
    await adminApi.deleteAnnouncement('announcement-1')
    const probe = await adminApi.probeChannel('channel-1')

    expect(probe).toMatchObject({
      processingProfile: 'audio_resync',
      videoProfile: 'High',
      gopSeconds: 2.4,
      avOffsetMs: 140,
    })

    expect(httpMock.patch).toHaveBeenNthCalledWith(1, '/draft/hotel', {
      welcome_message: '新欢迎词',
      gallery_asset_ids: [],
    })
    expect(httpMock.post).toHaveBeenNthCalledWith(1, '/draft/channels', expect.objectContaining({
      logo_asset_id: null,
      sort_order: 0,
      source_type: 'rtsp',
      source_url: 'rtsp://user:pass@example/live',
      source_username: 'user',
      source_password: 'pass',
      source_headers: { Authorization: 'secret' },
      source_mode: 'unicast',
      multicast_address: '239.3.1.129',
      multicast_port: 8008,
    }))
    expect(httpMock.patch).toHaveBeenNthCalledWith(2, '/draft/channels/channel-1', {
      sort_order: 2,
      source_mode: 'multicast',
      multicast_address: '239.3.1.129',
      multicast_port: 8008,
    })
    expect(httpMock.post).toHaveBeenNthCalledWith(2, '/draft/announcements', expect.objectContaining({
      starts_at: '2026-08-13T08:00:00+08:00',
      ends_at: '2026-08-14T08:00:00+08:00',
      sort_order: 1,
    }))
    expect(httpMock.patch).toHaveBeenNthCalledWith(3, '/draft/announcements/announcement-1', {
      starts_at: '2026-08-15T08:00:00+08:00',
    })
    expect(httpMock.delete).toHaveBeenCalledWith('/draft/channels/channel-1')
    expect(httpMock.delete).toHaveBeenCalledWith('/draft/announcements/announcement-1')
    expect(httpMock.post).toHaveBeenNthCalledWith(3, '/draft/channels/channel-1/probe')
    expect(probe).toMatchObject({ videoCodec: 'h264', frameRate: 25, bitrateBps: 4_000_000 })
  })

  it('覆盖资源上传、查询、删除和内容 URL', async () => {
    const assetApi = {
      id: 'asset-1',
      storage_key: 'ab/logo.png',
      original_filename: 'logo.png',
      content_type: 'image/png',
      size_bytes: 128,
    }
    httpMock.get.mockResolvedValue({ data: [assetApi] })
    httpMock.post.mockResolvedValue({ data: assetApi })
    httpMock.delete.mockResolvedValue({ data: undefined })
    const file = new File(['png'], 'logo.png', { type: 'image/png' })

    const listed = await adminApi.listAssets()
    const uploaded = await adminApi.uploadAsset(file)
    await adminApi.deleteAsset('asset-1')

    expect(httpMock.get).toHaveBeenCalledWith('/assets')
    expect(httpMock.post).toHaveBeenCalledWith('/assets', expect.any(FormData))
    expect(httpMock.delete).toHaveBeenCalledWith('/assets/asset-1')
    expect(listed[0]).toMatchObject({ storageKey: 'ab/logo.png', sizeBytes: 128 })
    expect(uploaded.originalFilename).toBe('logo.png')
    expect(adminApi.assetContentUrl('ab/logo.png')).toBe('/api/v1/admin/assets/content/ab%2Flogo.png')
  })
})

describe('adminApi 发布、运行状态、终端和历史契约', () => {
  it('映射发布结果、当前版本和发布任务', async () => {
    httpMock.post.mockResolvedValue({
      data: { id: 'version-id', version: 2, created_at: 'now', job_id: 'job-id' },
    })
    httpMock.get
      .mockResolvedValueOnce({
        data: { id: 'version-id', version: 2, created_at: 'now', public_payload: { hotel: null, channels: [], announcements: [] } },
      })
      .mockResolvedValueOnce({
        data: { id: 'job-id', status: 'succeeded', version: 2, message: '配置发布成功', created_at: 'now' },
      })

    const result = await adminApi.publish()
    const current = await adminApi.getCurrentPublishedVersion()
    const job = await adminApi.getPublishJob('job-id')

    expect(httpMock.post).toHaveBeenCalledWith('/publish', undefined, { timeout: 120_000 })
    expect(httpMock.get).toHaveBeenNthCalledWith(1, '/publish/current')
    expect(httpMock.get).toHaveBeenNthCalledWith(2, '/publish/jobs/job-id')
    expect(result).toEqual({ id: 'version-id', version: 2, createdAt: 'now', jobId: 'job-id' })
    expect(current.publicPayload.channels).toEqual([])
    expect(job.createdAt).toBe('now')
  })

  it('覆盖 runtime summary、streams、terminals、logs 及基于日志的发布历史适配', async () => {
    httpMock.get
      .mockResolvedValueOnce({
        data: {
          channels: { total: 8, running: 7, reconnecting: 1, error: 0 },
          paths: { total: 8, ready: 7 },
          rtsp_sessions: { total: 100, publishers: 8, readers: 92 },
          aggregate_bitrate_bps: 400_000_000,
          terminals: { total: 100, online: 98 },
          recent_errors: [],
          generated_at: 'now',
        },
      })
      .mockResolvedValueOnce({
        data: [{ channel_id: 'channel-1', number: 1, name: 'CCTV-1', media_path: '/live/cctv1', state: 'running', retry_count: 1, last_error: null, last_started_at: 'now', path_ready: true, publishers: 1, readers: 12, processing_profile: 'copy', input_video_codec: 'h264', input_audio_codec: 'aac', output_video_codec: 'h264', output_audio_codec: 'aac', width: 1920, height: 1080, frame_rate: 25, bitrate_bps: 4_128_000, gop_seconds: 2.4, av_offset_ms: 140, hls_ready: true, recent_log: '[mpegts] DTS out of order' }],
      })
      .mockResolvedValueOnce({
        data: [{ device_id: 'device-1', installation_id: 'box-1', ip_address: '192.168.1.10', android_version: '12', app_version: '1.0', current_channel_id: 'channel-1', configuration_version: 2, last_seen_at: 'now', online: true }],
      })
      .mockResolvedValueOnce({
        data: { items: [{ id: 'log-1', level: 'error', action: 'stream.error', actor_admin_id: null, channel_id: 'channel-1', terminal_id: null, details: { message: 'failed' }, created_at: 'now' }], next_cursor: 'next' },
      })
      .mockResolvedValueOnce({
        data: {
          items: [
            { id: 'publish-1', level: 'info', action: '发布成功', actor_admin_id: 'admin-1', channel_id: null, terminal_id: null, details: { status: 'succeeded', version: 2, message: '配置发布成功' }, created_at: 'now' },
            { id: 'other-1', level: 'info', action: '终端注册', actor_admin_id: null, channel_id: null, terminal_id: 'terminal-1', details: {}, created_at: 'now' },
          ],
          next_cursor: null,
        },
      })

    const summary = await adminApi.getRuntimeSummary()
    const streams = await adminApi.listRuntimeStreams()
    const terminals = await adminApi.listTerminals()
    const logs = await adminApi.listRuntimeLogs({ channelId: 'channel-1', startsAt: 'start', limit: 20 })
    const history = await adminApi.listPublishHistory()

    expect(summary).toMatchObject({ aggregateBitrateBps: 400_000_000, rtspSessions: { readers: 92 }, generatedAt: 'now' })
    expect(streams[0]).toMatchObject({
      channelId: 'channel-1', retryCount: 1, pathReady: true,
      processingProfile: 'copy', outputVideoCodec: 'h264', outputAudioCodec: 'aac',
      width: 1920, height: 1080, gopSeconds: 2.4, avOffsetMs: 140,
      hlsReady: true, recentLog: '[mpegts] DTS out of order',
    })
    expect(terminals[0]).toMatchObject({ deviceId: 'device-1', configurationVersion: 2, lastSeenAt: 'now' })
    expect(httpMock.get).toHaveBeenNthCalledWith(4, '/runtime/logs', {
      params: { channel_id: 'channel-1', starts_at: 'start', limit: 20 },
    })
    expect(logs).toMatchObject({ nextCursor: 'next' })
    expect(httpMock.get).toHaveBeenNthCalledWith(5, '/runtime/logs', { params: { limit: 200 } })
    expect(history).toEqual([
      { id: 'publish-1', actorAdminId: 'admin-1', status: 'succeeded', version: 2, message: '配置发布成功', createdAt: 'now' },
    ])
  })

  it('API 方法解构调用时不依赖 this 绑定', async () => {
    httpMock.patch.mockResolvedValue({ data: hotelApi })
    httpMock.get.mockResolvedValue({ data: { items: [], next_cursor: null } })
    const { updateHotelDraft, listPublishHistory } = adminApi

    await updateHotelDraft({ name: '解构调用' })
    await listPublishHistory()

    expect(httpMock.patch).toHaveBeenCalledWith('/draft/hotel', { name: '解构调用' })
    expect(httpMock.get).toHaveBeenCalledWith('/runtime/logs', { params: { limit: 200 } })
  })
})

describe('adminApi 录像管理契约', () => {
  it('映射录像概览、频道范围和预览清单，并保留 UTC 字符串', async () => {
    httpMock.get
      .mockResolvedValueOnce({
        data: {
          state: 'normal', retention_hours: 12, total_bytes: 1_000, used_bytes: 400,
          free_bytes: 600, pause_threshold_bytes: 100, estimated_writable_seconds: 64_800,
          recorder: { state: 'synced', last_error: null }, alert: null, service_error: null,
        },
      })
      .mockResolvedValueOnce({
        data: {
          items: [{
            channel_id: 'channel-1', number: 2, name: '新闻频道', recorder_state: 'synced',
            earliest: '2026-08-24T00:00:00Z', latest: '2026-08-24T01:00:00Z',
            playable_seconds: 3000, gap_count: 1, last_write: '2026-08-24T00:59:00Z',
            ranges: [{ start: '2026-08-24T00:00:00Z', end: '2026-08-24T00:30:00Z' }],
            gaps: [{ start: '2026-08-24T00:30:00Z', end: '2026-08-24T00:40:00Z' }],
          }],
          service_error: null,
        },
      })
      .mockResolvedValueOnce({
        data: {
          requested_start: '2026-08-24T00:00:00Z', actual_start: '2026-08-24T00:00:00Z',
          latest: '2026-08-24T00:30:00Z', next_available_start: null,
          blocks: [{ start: '2026-08-24T00:00:00Z', duration_seconds: 1800, url: '/playback/get?x=1' }],
        },
      })

    const api = adminApi as typeof adminApi & {
      getRecordingOverview: () => Promise<any>
      listRecordingChannels: () => Promise<any>
      getRecordingManifest: (channelId: string, start: string) => Promise<any>
    }
    const overview = await api.getRecordingOverview()
    const channels = await api.listRecordingChannels()
    const manifest = await api.getRecordingManifest('channel-1', '2026-08-24T00:00:00Z')

    expect(overview).toMatchObject({ retentionHours: 12, totalBytes: 1_000, recorder: { lastError: null } })
    expect(channels.items[0]).toMatchObject({ channelId: 'channel-1', playableSeconds: 3000 })
    expect(channels.items[0].ranges[0]).toEqual({ start: '2026-08-24T00:00:00Z', end: '2026-08-24T00:30:00Z' })
    expect(manifest.blocks[0]).toEqual({ start: '2026-08-24T00:00:00Z', durationSeconds: 1800, url: '/playback/get?x=1' })
    expect(httpMock.get).toHaveBeenNthCalledWith(1, '/recordings/overview')
    expect(httpMock.get).toHaveBeenNthCalledWith(2, '/recordings/channels')
    expect(httpMock.get).toHaveBeenNthCalledWith(3, '/recordings/channels/channel-1/manifest', {
      params: { start: '2026-08-24T00:00:00Z' },
    })
  })

  it('序列化可选清理范围并保留预览错误代码', async () => {
    httpMock.post.mockResolvedValue({ data: { deleted_count: 2, skipped_active_count: 1, reclaimed_bytes: 4096 } })
    httpMock.get.mockRejectedValue({ response: { data: { detail: { code: 'RECORDING_GAP', message: '该时间段无录像' } } } })
    const api = adminApi as typeof adminApi & { getRecordingManifest: (channelId: string, start: string) => Promise<any> }

    const cleanup = await api.cleanupRecordings({ channelIds: ['channel-2', 'channel-1'], cutoff: '2026-08-24T00:00:00Z' })
    await api.cleanupRecordings({ channelIds: ['channel-2'] })
    await api.cleanupRecordings({ cutoff: '2026-08-24T00:00:00Z' })
    await expect(api.getRecordingManifest('channel-1', '2026-08-24T00:30:00Z')).rejects.toMatchObject({
      code: 'RECORDING_GAP', message: '该时间段无录像',
    })

    expect(cleanup).toEqual({ deletedCount: 2, skippedActiveCount: 1, reclaimedBytes: 4096 })
    expect(httpMock.post).toHaveBeenNthCalledWith(1, '/recordings/cleanup', {
      channel_ids: ['channel-2', 'channel-1'], cutoff: '2026-08-24T00:00:00Z',
    })
    expect(httpMock.post).toHaveBeenNthCalledWith(2, '/recordings/cleanup', { channel_ids: ['channel-2'] })
    expect(httpMock.post).toHaveBeenNthCalledWith(3, '/recordings/cleanup', { cutoff: '2026-08-24T00:00:00Z' })
  })

  it('将未知录像容量状态收敛为服务异常并保留操作提示', async () => {
    httpMock.get.mockResolvedValue({
      data: {
        state: 'capacity_unknown', retention_hours: 12, total_bytes: 1_000, used_bytes: 400,
        free_bytes: 600, pause_threshold_bytes: 100, estimated_writable_seconds: 64_800,
        recorder: { state: 'synced', last_error: null }, alert: null, service_error: null,
      },
    })

    const overview = await adminApi.getRecordingOverview()

    expect(overview).toMatchObject({
      state: 'error', alert: '服务异常', serviceError: '录像容量状态异常，已按服务异常处理',
    })
  })

  it('将未知预览错误收敛为录像服务不可用', async () => {
    httpMock.get.mockRejectedValue({ response: { data: { detail: { code: 'INTERNAL_PATH', message: 'private details' } } } })
    const api = adminApi as typeof adminApi & { getRecordingManifest: (channelId: string, start: string) => Promise<any> }

    await expect(api.getRecordingManifest('channel-1', '2026-08-24T00:00:00Z')).rejects.toMatchObject({
      code: 'RECORDER_UNAVAILABLE', message: '录像服务暂不可用',
    })
  })
})
