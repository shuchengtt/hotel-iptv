import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(),
  listChannels: vi.fn(),
  listAnnouncements: vi.fn(),
  listAssets: vi.fn(),
  listRuntimeStreams: vi.fn(),
  updateChannel: vi.fn(),
  probeChannel: vi.fn(),
  uploadAsset: vi.fn(),
}))

vi.mock('@/api/admin', () => ({ adminApi: api }))

import ChannelsView from '@/views/ChannelsView.vue'

const hotel = {
  id: 'hotel-1', name: '演示酒店', logoAssetId: null, welcomeMessage: '欢迎入住',
  description: '', phone: '', address: '', galleryAssetIds: [],
}

const channels = Array.from({ length: 8 }, (_, index) => ({
  id: `channel-${index + 1}`,
  number: index + 1,
  name: `CCTV-${index + 1}`,
  slug: `cctv-${index + 1}`,
  logoAssetId: null,
  sortOrder: index + 1,
  enabled: true,
  sourceType: 'rtsp' as const,
  sourceUrl: `rtsp://********@source.local/live/${index + 1}?token=********`,
  sourceUsername: index === 0 ? 'viewer' : null,
  sourcePassword: index === 0 ? '********' : null,
  sourceHeaders: {},
  mediaPath: `/live/cctv-${index + 1}`,
}))

function mountView() {
  return mount(ChannelsView, {
    attachTo: document.body,
    global: { plugins: [ElementPlus] },
  })
}

describe('ChannelsView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    api.getHotel.mockResolvedValue(structuredClone(hotel))
    api.listChannels.mockResolvedValue(structuredClone(channels))
    api.listAnnouncements.mockResolvedValue([])
    api.listAssets.mockResolvedValue([])
    api.listRuntimeStreams.mockResolvedValue([
      { channelId: 'channel-1', number: 1, name: 'CCTV-1', mediaPath: '/live/cctv-1', state: 'running', retryCount: 0, lastError: null, lastStartedAt: 'now', pathReady: true, publishers: 1, readers: 12 },
    ])
    api.updateChannel.mockImplementation(async (id, patch) => ({
      ...channels.find((item) => item.id === id),
      ...patch,
    }))
  })

  it('renders eight seeded CCTV rows and runtime state', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.findAll('[data-testid^="channel-row-"]')).toHaveLength(8)
    expect(wrapper.text()).toContain('CCTV-1')
    expect(wrapper.text()).toContain('运行中')
    expect(wrapper.text()).toContain('12')
  })

  it('validates unique channel numbers and only patches explicitly changed fields', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="edit-channel-1"]').trigger('click')
    await flushPromises()

    const number = document.querySelector('[data-testid="channel-number"] input') as HTMLInputElement
    number.value = '2'
    number.dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="save-channel"]') as HTMLButtonElement).click()
    await flushPromises()
    expect(document.body.textContent).toContain('频道号不能重复')
    expect(api.updateChannel).not.toHaveBeenCalled()

    number.value = '1'
    number.dispatchEvent(new Event('input', { bubbles: true }))
    const name = document.querySelector('[data-testid="channel-name"]') as HTMLInputElement
    name.value = 'CCTV-1 综合'
    name.dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="save-channel"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(api.updateChannel).toHaveBeenCalledWith('channel-1', { name: 'CCTV-1 综合' })
    expect(api.updateChannel.mock.calls[0]?.[1]).not.toHaveProperty('sourceUrl')
    expect(api.updateChannel.mock.calls[0]?.[1]).not.toHaveProperty('sourcePassword')
  })

  it('probes a channel and redacts source credentials in errors', async () => {
    api.probeChannel.mockRejectedValue({
      response: { data: { detail: 'rtsp://admin:password@camera.local/live?token=real-secret 连接失败' } },
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="edit-channel-1"]').trigger('click')
    await flushPromises()
    ;(document.querySelector('[data-testid="probe-channel"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(document.body.textContent).toContain('连接失败')
    expect(document.body.textContent).not.toContain('password')
    expect(document.body.textContent).not.toContain('real-secret')
  })

  it('reorders and toggles channels through draft endpoints', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="move-down-channel-1"]').trigger('click')
    await flushPromises()
    expect(api.updateChannel).toHaveBeenCalledWith('channel-1', { sortOrder: 2 })
    expect(api.updateChannel).toHaveBeenCalledWith('channel-2', { sortOrder: 1 })

    await wrapper.get('[data-testid="toggle-channel-1"]').trigger('click')
    await flushPromises()
    expect(api.updateChannel).toHaveBeenCalledWith('channel-1', { enabled: false })
  })
})
