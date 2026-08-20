import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import type {
  AnnouncementDraft,
  Asset,
  ChannelDraft,
  HotelDraft,
} from '@/types/contracts'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(),
  listChannels: vi.fn(),
  listAnnouncements: vi.fn(),
  listAssets: vi.fn(),
  updateHotel: vi.fn(),
  createChannel: vi.fn(),
  updateChannel: vi.fn(),
  deleteChannel: vi.fn(),
  createAnnouncement: vi.fn(),
  updateAnnouncement: vi.fn(),
  deleteAnnouncement: vi.fn(),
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

describe('draft store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    localStorage.clear()
    api.getHotel.mockResolvedValue(structuredClone(hotel))
    api.listChannels.mockResolvedValue([structuredClone(channel)])
    api.listAnnouncements.mockResolvedValue([structuredClone(announcement)])
    api.listAssets.mockResolvedValue([structuredClone(asset)])
  })

  it('loads the actual server draft endpoints into one in-memory draft', async () => {
    const store = useDraftStore()

    await store.loadDraft()

    expect(api.getHotel).toHaveBeenCalledOnce()
    expect(api.listChannels).toHaveBeenCalledOnce()
    expect(api.listAnnouncements).toHaveBeenCalledOnce()
    expect(api.listAssets).toHaveBeenCalledOnce()
    expect(store.hotel?.name).toBe('演示酒店')
    expect(store.channels[0]?.sourceUrl).toContain('token=secret')
    expect(store.announcements[0]?.content).toContain('07:00')
    expect(store.assets[0]?.contentUrl).toContain('logo.png')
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
