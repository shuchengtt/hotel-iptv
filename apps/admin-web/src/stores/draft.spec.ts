import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import type {
  AnnouncementDraft,
  Asset,
  ChannelDraft,
  HotelDraft,
  VodTitleDraft,
} from '@/types/contracts'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(),
  listChannels: vi.fn(),
  listAnnouncements: vi.fn(),
  listAssets: vi.fn(),
  listVodTitles: vi.fn(),
  updateHotel: vi.fn(),
  createChannel: vi.fn(),
  updateChannel: vi.fn(),
  deleteChannel: vi.fn(),
  createAnnouncement: vi.fn(),
  updateAnnouncement: vi.fn(),
  deleteAnnouncement: vi.fn(),
  createVodTitle: vi.fn(),
  updateVodTitle: vi.fn(),
  deleteVodTitle: vi.fn(),
  uploadVodEpisode: vi.fn(),
  updateVodEpisode: vi.fn(),
  deleteVodEpisode: vi.fn(),
}))

vi.mock('@/api/admin', () => ({ adminApi: api }))

import { useDraftStore } from '@/stores/draft'

const hotel: HotelDraft = {
  id: 'hotel-1',
  name: '演示酒店',
  logoAssetId: null,
  welcomeMessage: '欢迎入住',
  description: '酒店介绍',
  phone: '010-12345678',
  address: '北京市演示路 1 号',
  galleryAssetIds: [],
}

const channel: ChannelDraft = {
  id: 'channel-1',
  number: 1,
  name: 'CCTV-1 综合',
  slug: 'cctv-1',
  logoAssetId: null,
  sortOrder: 1,
  enabled: true,
  sourceType: 'rtsp',
  sourceUrl: 'rtsp://source.local/live?token=secret',
  sourceUsername: null,
  sourcePassword: null,
  sourceHeaders: {},
  sourceMode: 'unicast',
  multicastAddress: '',
  multicastPort: null,
  mediaPath: '/live/cctv-1',
}

const announcement: AnnouncementDraft = {
  id: 'announcement-1',
  title: '早餐通知',
  summary: '早餐时间调整',
  content: '早餐供应时间为 07:00 至 10:00。',
  startsAt: '2026-08-13T07:00:00+08:00',
  endsAt: '2026-08-14T10:00:00+08:00',
  sortOrder: 1,
  enabled: true,
}

const asset: Asset = {
  id: 'asset-1',
  storageKey: 'logo.png',
  originalFilename: 'logo.png',
  contentType: 'image/png',
  sizeBytes: 1024,
  contentUrl: '/api/v1/admin/assets/content/logo.png',
}

const vodTitle: VodTitleDraft = {
  id: 'vod-title-1',
  title: '演示电影',
  category: 'movie',
  coverAssetId: null,
  introduction: '本地演示内容',
  sortOrder: 1,
  enabled: false,
  episodes: [],
  createdAt: '2026-08-22T10:00:00+08:00',
  updatedAt: '2026-08-22T10:00:00+08:00',
}

describe('draft store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    localStorage.clear()
    api.getHotel.mockResolvedValue(structuredClone(hotel))
    api.listChannels.mockResolvedValue([structuredClone(channel)])
    api.listAnnouncements.mockResolvedValue([structuredClone(announcement)])
    api.listAssets.mockResolvedValue([structuredClone(asset)])
    api.listVodTitles.mockResolvedValue([structuredClone(vodTitle)])
  })

  it('loads the actual server draft endpoints into one in-memory draft', async () => {
    const store = useDraftStore()

    await store.loadDraft()

    expect(api.getHotel).toHaveBeenCalledOnce()
    expect(api.listChannels).toHaveBeenCalledOnce()
    expect(api.listAnnouncements).toHaveBeenCalledOnce()
    expect(api.listAssets).toHaveBeenCalledOnce()
    expect(api.listVodTitles).toHaveBeenCalledOnce()
    expect(store.hotel?.name).toBe('演示酒店')
    expect(store.channels[0]?.sourceUrl).toContain('token=secret')
    expect(store.announcements[0]?.content).toContain('07:00')
    expect(store.assets[0]?.contentUrl).toContain('logo.png')
    expect(store.vodTitles[0]?.title).toBe('演示电影')
    expect(store.dirtySections).toEqual([])
  })

  it('updates VOD titles and episodes while marking only the VOD section dirty', async () => {
    const episode = {
      id: 'episode-1', titleId: vodTitle.id, episodeNumber: 1, name: '第一集',
      mediaUrl: '/vod-media/episode.mp4', originalFilename: 'episode.mp4',
      contentType: 'video/mp4', sizeBytes: 1024, durationMs: 60_000,
      width: 1920, height: 1080, videoCodec: 'h264' as const, audioCodec: 'aac' as const,
      sortOrder: 1, enabled: true, createdAt: 'now', updatedAt: 'now',
    }
    api.updateVodTitle.mockResolvedValue({ ...vodTitle, enabled: true })
    api.uploadVodEpisode.mockResolvedValue(episode)
    const store = useDraftStore()
    await store.loadDraft()

    await store.saveVodTitle(vodTitle.id, { enabled: true })
    await store.uploadVodEpisode(vodTitle.id, new File(['video'], 'episode.mp4'), {
      episodeNumber: 1, name: '第一集', sortOrder: 1, enabled: true,
    })

    expect(store.vodTitles[0]?.enabled).toBe(true)
    expect(store.vodTitles[0]?.episodes).toEqual([episode])
    expect(store.dirtySections).toEqual(['vod'])
    store.markPublished()
    expect(store.vodTitles[0]?.episodes).toEqual([episode])
    expect(store.dirtySections).toEqual([])
  })

  it('tracks each edited content section and can reset local edits to the latest server draft', async () => {
    const store = useDraftStore()
    await store.loadDraft()

    store.editHotel({ name: '本地未保存名称' })
    store.upsertChannel({ ...store.channels[0]!, name: '本地未保存频道' })
    store.upsertAnnouncement({
      ...store.announcements[0]!,
      title: '本地未保存公告',
    })

    expect(store.dirtySections).toEqual(['hotel', 'channels', 'announcements'])

    store.resetToServerDraft()

    expect(store.hotel?.name).toBe('演示酒店')
    expect(store.channels[0]?.name).toBe('CCTV-1 综合')
    expect(store.announcements[0]?.title).toBe('早餐通知')
    expect(store.dirtySections).toEqual([])
  })

  it('keeps source addresses in memory and never persists draft data to localStorage', async () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem')
    const store = useDraftStore()

    await store.loadDraft()
    store.upsertChannel({
      ...store.channels[0]!,
      sourceUrl: 'https://example.test/live.m3u8?authorization=private',
    })

    expect(store.channels[0]?.sourceUrl).toContain('authorization=private')
    expect(setItem).not.toHaveBeenCalled()
    expect(localStorage.length).toBe(0)
  })

  it('updates the latest server snapshot after saving without publishing', async () => {
    api.updateHotel.mockResolvedValue({ ...hotel, name: '已保存草稿名称' })
    const store = useDraftStore()
    await store.loadDraft()

    await store.saveHotel({ name: '已保存草稿名称' })
    store.editHotel({ name: '另一次本地修改' })
    store.resetToServerDraft()

    expect(api.updateHotel).toHaveBeenCalledWith({ name: '已保存草稿名称' })
    expect(store.hotel?.name).toBe('已保存草稿名称')
    expect(store.dirtySections).toEqual(['hotel'])
  })

  it('reacts after dirty sections are read before the initial draft load', async () => {
    api.updateHotel.mockResolvedValue({ ...hotel, name: '已保存草稿名称' })
    const store = useDraftStore()
    expect(store.dirtySections).toEqual([])

    await store.loadDraft()
    await store.saveHotel({ name: '已保存草稿名称' })

    expect(store.dirtySections).toEqual(['hotel'])
  })

  it('deduplicates concurrent draft loads', async () => {
    let resolveHotel!: (value: HotelDraft) => void
    api.getHotel.mockReturnValue(new Promise((resolve) => {
      resolveHotel = resolve
    }))
    const store = useDraftStore()

    const first = store.loadDraft()
    const second = store.loadDraft()
    resolveHotel(structuredClone(hotel))
    await Promise.all([first, second])

    expect(api.getHotel).toHaveBeenCalledOnce()
    expect(api.listChannels).toHaveBeenCalledOnce()
    expect(store.loaded).toBe(true)
  })

  it('does not promote unrelated local channel edits into the server snapshot', async () => {
    const secondChannel = { ...channel, id: 'channel-2', number: 2, name: 'CCTV-2 财经' }
    api.listChannels.mockResolvedValue([structuredClone(channel), structuredClone(secondChannel)])
    api.updateChannel.mockResolvedValue({ ...channel, name: '已保存频道名称' })
    const store = useDraftStore()
    await store.loadDraft()

    store.upsertChannel({ ...store.channels[1]!, name: '另一频道未保存修改' })
    await store.saveChannel(channel.id, { name: '已保存频道名称' })
    store.resetToServerDraft()

    expect(store.channels[0]?.name).toBe('已保存频道名称')
    expect(store.channels[1]?.name).toBe('CCTV-2 财经')
    expect(store.dirtySections).toEqual(['channels'])
  })
})
