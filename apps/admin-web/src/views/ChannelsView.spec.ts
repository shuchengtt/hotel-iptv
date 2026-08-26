import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(),
  listChannels: vi.fn(),
  listAnnouncements: vi.fn(),
  listAssets: vi.fn(),
  listVodTitles: vi.fn(),
  listRuntimeStreams: vi.fn(),
  updateChannel: vi.fn(),
  deleteChannel: vi.fn(),
  probeChannel: vi.fn(),
  uploadAsset: vi.fn(),
}))

vi.mock('@/api/admin', () => ({ adminApi: api }))

import ChannelsView from '@/views/ChannelsView.vue'
import { useDraftStore } from '@/stores/draft'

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
  sourceMode: 'unicast' as const,
  multicastAddress: '',
  multicastPort: null,
  mediaPath: `/live/draft-cctv-${index + 1}`,
}))

const ChannelPreviewDialogStub = defineComponent({
  name: 'ChannelPreviewDialog',
  props: {
    modelValue: { type: Boolean, required: true },
    channel: { type: Object, default: null },
    stream: { type: Object, default: null },
  },
  emits: ['update:modelValue'],
  template: '<div v-if="modelValue" data-testid="preview-dialog">频道预览</div>',
})

function mountView() {
  return mount(ChannelsView, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus],
      stubs: { ChannelPreviewDialog: ChannelPreviewDialogStub },
    },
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
    api.listVodTitles.mockResolvedValue([])
    api.listRuntimeStreams.mockResolvedValue([
      { channelId: 'channel-1', number: 1, name: 'CCTV-1', mediaPath: '/live/cctv-1', state: 'running', retryCount: 0, lastError: null, lastStartedAt: 'now', pathReady: true, publishers: 1, readers: 12, processingProfile: 'copy', inputVideoCodec: 'h264', inputAudioCodec: 'aac', outputVideoCodec: 'h264', outputAudioCodec: 'aac', width: 1920, height: 1080, frameRate: 25, bitrateBps: 4_128_000, gopSeconds: 2.4, avOffsetMs: 140, hlsReady: true, recentLog: null },
    ])
    api.updateChannel.mockImplementation(async (id, patch) => ({
      ...channels.find((item) => item.id === id),
      ...patch,
    }))
    api.deleteChannel.mockResolvedValue(undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('renders eight seeded CCTV rows and runtime state', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.findAll('[data-testid^="channel-row-"]')).toHaveLength(8)
    expect(wrapper.text()).toContain('CCTV-1')
    expect(wrapper.text()).toContain('运行中')
    expect(wrapper.text()).toContain('12')
    expect(wrapper.text()).toContain('1920 × 1080')
    expect(wrapper.text()).toContain('原码转封装')
    expect(wrapper.text()).toContain('切台可能超过 2 秒')
    expect(wrapper.text()).toContain('音画同步偏差 140 ms')
  })

  it('summarizes service health and filters channels by name', async () => {
    const wrapper = mountView()
    await flushPromises()

    const summary = wrapper.get('[data-testid="channel-health-summary"]')
    expect(summary.text()).toContain('已启用频道')
    expect(summary.text()).toContain('8 / 8')
    expect(summary.text()).toContain('正常运行')
    expect(summary.text()).toContain('1')

    await wrapper.get('[data-testid="channel-search"]').setValue('CCTV-2')
    expect(wrapper.findAll('[data-testid^="channel-row-"]')).toHaveLength(1)
    expect(wrapper.text()).toContain('CCTV-2')
    expect(wrapper.text()).not.toContain('CCTV-3')
  })

  it('shows probe compatibility details and publish warnings in the edit drawer', async () => {
    api.probeChannel.mockResolvedValue({
      videoCodec: 'h264', audioCodec: 'mp2', width: 1920, height: 1080,
      frameRate: 25, bitrateBps: 4_128_000, compatible: true,
      processingProfile: 'audio_resync', videoProfile: 'High', videoLevel: 41,
      pixelFormat: 'yuv420p', videoBitrateBps: 4_000_000, audioSampleRate: 48_000,
      audioChannels: 2, audioBitrateBps: 128_000, gopSeconds: 2.4, avOffsetMs: 140,
      timestampDiscontinuities: 0, decodeErrors: 0,
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="edit-channel-1"]').trigger('click')
    await flushPromises()
    ;(document.querySelector('[data-testid="probe-channel"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(document.body.textContent).toContain('信号源兼容')
    expect(document.body.textContent).toContain('音频同步修正')
    expect(document.body.textContent).toContain('GOP 2.4 秒')
    expect(document.body.textContent).toContain('音画偏移 140 ms')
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

  it('shows the selected multicast source fields and list protocol', async () => {
    api.listChannels.mockResolvedValue([
      {
        ...structuredClone(channels[0]!),
        sourceMode: 'multicast',
        multicastAddress: '239.3.1.129',
        multicastPort: 8008,
      },
      ...structuredClone(channels.slice(1)),
    ])
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('组播 · UDP')
    await wrapper.get('[data-testid="edit-channel-1"]').trigger('click')
    await flushPromises()

    expect(document.querySelector('[data-testid="source-mode-multicast"]')?.getAttribute('aria-pressed')).toBe('true')
    expect(document.querySelector('[data-testid="multicast-address"]')).not.toBeNull()
    expect(document.querySelector('[data-testid="multicast-port"]')).not.toBeNull()
    expect(document.querySelector('[data-testid="channel-source-url"]')).toBeNull()
  })

  it('validates multicast address and port before saving the selected mode', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="edit-channel-1"]').trigger('click')
    await flushPromises()

    ;(document.querySelector('[data-testid="source-mode-multicast"]') as HTMLButtonElement).click()
    await flushPromises()
    const address = document.querySelector('[data-testid="multicast-address"]') as HTMLInputElement
    address.value = '192.168.1.10'
    address.dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="save-channel"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(document.body.textContent).toContain('请输入有效的 IPv4 组播地址')
    expect(api.updateChannel).not.toHaveBeenCalled()

    address.value = '239.3.1.129'
    address.dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="save-channel"]') as HTMLButtonElement).click()
    await flushPromises()
    expect(document.body.textContent).toContain('请输入 1 至 65535 的组播端口')
    expect(api.updateChannel).not.toHaveBeenCalled()

    const port = document.querySelector('[data-testid="multicast-port"] input') as HTMLInputElement
    port.value = '8008'
    port.dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="save-channel"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(api.updateChannel).toHaveBeenCalledWith('channel-1', {
      sourceMode: 'multicast',
      multicastAddress: '239.3.1.129',
      multicastPort: 8008,
    })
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

  it('passes the published runtime path to the preview dialog', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="preview-channel-1"]').trigger('click')
    await flushPromises()

    const dialog = wrapper.getComponent(ChannelPreviewDialogStub)
    expect(dialog.props('modelValue')).toBe(true)
    expect(dialog.props('stream')).toMatchObject({
      channelId: 'channel-1',
      mediaPath: '/live/cctv-1',
      pathReady: true,
    })
    expect(dialog.props('stream')).not.toHaveProperty('sourceUrl')
    expect(dialog.props('stream')).not.toMatchObject({ mediaPath: '/live/draft-cctv-1' })
  })

  it('refreshes runtime streams after a configuration is published', async () => {
    api.listRuntimeStreams
      .mockResolvedValueOnce([
        { channelId: 'channel-1', number: 1, name: 'CCTV-1', mediaPath: '/live/cctv-1', state: 'starting', retryCount: 0, lastError: null, lastStartedAt: 'now', pathReady: false, publishers: 0, readers: 0 },
      ])
      .mockResolvedValueOnce([
        { channelId: 'channel-1', number: 1, name: 'CCTV-1', mediaPath: '/live/cctv-1', state: 'running', retryCount: 0, lastError: null, lastStartedAt: 'now', pathReady: true, publishers: 1, readers: 0 },
      ])
    const wrapper = mountView()
    await flushPromises()

    useDraftStore().markPublished()
    await flushPromises()
    await wrapper.get('[data-testid="preview-channel-1"]').trigger('click')

    expect(api.listRuntimeStreams).toHaveBeenCalledTimes(2)
    expect(wrapper.getComponent(ChannelPreviewDialogStub).props('stream')).toMatchObject({
      channelId: 'channel-1',
      state: 'running',
      pathReady: true,
    })
  })

  it('deletes only the selected channel draft after confirmation', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="delete-channel-2"]').trigger('click')
    await flushPromises()

    expect(api.deleteChannel).toHaveBeenCalledWith('channel-2')
    expect(wrapper.find('[data-testid="channel-row-channel-2"]').exists()).toBe(false)
  })

  it('does not delete a channel when confirmation is cancelled', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="delete-channel-2"]').trigger('click')
    await flushPromises()

    expect(api.deleteChannel).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="channel-row-channel-2"]').exists()).toBe(true)
  })

  it('keeps the channel row and reports a deletion API failure', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const errorMessage = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    api.deleteChannel.mockRejectedValueOnce(new Error('删除失败'))
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="delete-channel-2"]').trigger('click')
    await flushPromises()

    expect(errorMessage).toHaveBeenCalledWith('删除失败')
    expect(wrapper.find('[data-testid="channel-row-channel-2"]').exists()).toBe(true)
  })
})
