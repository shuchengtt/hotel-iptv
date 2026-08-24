import ElementPlus from 'element-plus'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const hls = vi.hoisted(() => ({
  supported: true,
  callbacks: new Map<string, (...args: unknown[]) => void>(),
  loadSource: vi.fn(),
  attachMedia: vi.fn(),
  destroy: vi.fn(),
  on: vi.fn((event: string, callback: (...args: unknown[]) => void) => {
    hls.callbacks.set(event, callback)
  }),
}))

vi.mock('hls.js', () => ({
  default: class MockHls {
    static Events = { MANIFEST_PARSED: 'manifestParsed', ERROR: 'error' }

    static isSupported(): boolean {
      return hls.supported
    }

    loadSource = hls.loadSource
    attachMedia = hls.attachMedia
    destroy = hls.destroy
    on = hls.on
  },
}))

import ChannelPreviewDialog from '@/components/ChannelPreviewDialog.vue'

const publishedStream = {
  channelId: 'channel-1',
  number: 1,
  name: '已发布 CCTV-1',
  mediaPath: '/live/published-cctv-1',
  state: 'running',
  retryCount: 0,
  lastError: null,
  lastStartedAt: 'now',
  pathReady: true,
  publishers: 1,
  readers: 2,
  processingProfile: 'copy' as const,
  inputVideoCodec: 'h264',
  inputAudioCodec: 'aac',
  outputVideoCodec: 'h264',
  outputAudioCodec: 'aac',
  width: 1920,
  height: 1080,
  frameRate: 25,
  bitrateBps: 4_128_000,
  gopSeconds: 2,
  avOffsetMs: 0,
  hlsReady: true,
  recentLog: null,
}

const mountedWrappers: VueWrapper[] = []

function mountDialog(stream: typeof publishedStream | null = publishedStream) {
  const wrapper = mount(ChannelPreviewDialog, {
    attachTo: document.body,
    props: {
      modelValue: true,
      channel: { number: 1, name: '草稿频道名称' },
      stream,
    },
    global: { plugins: [ElementPlus] },
  })
  mountedWrappers.push(wrapper)
  return wrapper
}

describe('ChannelPreviewDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    hls.callbacks.clear()
    hls.supported = true
    vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('')
    vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue(undefined)
    vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => undefined)
    vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => undefined)
  })

  afterEach(() => {
    mountedWrappers.splice(0).forEach((wrapper) => wrapper.unmount())
    vi.restoreAllMocks()
  })

  it('loads the currently published media path through the same-origin proxy', async () => {
    mountDialog()
    await flushPromises()

    expect(hls.loadSource).toHaveBeenCalledWith(
      '/preview-hls/live/published-cctv-1/index.m3u8',
    )
    expect(hls.attachMedia).toHaveBeenCalledWith(expect.any(HTMLVideoElement))
  })

  it('shows the offline state without constructing a player', async () => {
    const wrapper = mountDialog(null)
    await flushPromises()

    expect(wrapper.text()).toContain('当前已发布频道未在线')
    expect(hls.loadSource).not.toHaveBeenCalled()
  })

  it('treats a published stream whose path is not ready as offline', async () => {
    const wrapper = mountDialog({ ...publishedStream, pathReady: false })
    await flushPromises()

    expect(wrapper.text()).toContain('当前已发布频道未在线')
    expect(hls.loadSource).not.toHaveBeenCalled()
  })

  it('destroys the HLS instance and clears the video when the dialog closes', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    const video = wrapper.get('video').element as HTMLVideoElement

    await wrapper.setProps({ modelValue: false })
    await flushPromises()

    expect(hls.destroy).toHaveBeenCalledTimes(1)
    expect(video.pause).toHaveBeenCalled()
    expect(video.getAttribute('src')).toBeNull()
  })

  it('shows a playback error after a fatal HLS failure', async () => {
    const wrapper = mountDialog()
    await flushPromises()

    hls.callbacks.get('error')?.('error', { fatal: true })
    await nextTick()

    expect(wrapper.text()).toContain('频道预览失败，请检查本地流状态')
  })

  it('falls back to native HLS when MSE is unavailable', async () => {
    hls.supported = false
    vi.mocked(HTMLMediaElement.prototype.canPlayType).mockReturnValue('maybe')
    const wrapper = mountDialog()
    await flushPromises()

    expect(wrapper.get('video').attributes('src')).toBe(
      '/preview-hls/live/published-cctv-1/index.m3u8',
    )
    expect(hls.loadSource).not.toHaveBeenCalled()
  })

  it('recreates an MSE player after reopening when Chrome reports native HLS support', async () => {
    vi.mocked(HTMLMediaElement.prototype.canPlayType).mockReturnValue('maybe')
    const wrapper = mountDialog()
    await flushPromises()

    expect(hls.loadSource).toHaveBeenCalledTimes(1)
    await wrapper.setProps({ modelValue: false })
    await flushPromises()
    await wrapper.setProps({ modelValue: true })
    await flushPromises()

    expect(hls.destroy).toHaveBeenCalledTimes(1)
    expect(hls.loadSource).toHaveBeenCalledTimes(2)
    expect(hls.attachMedia).toHaveBeenCalledTimes(2)
  })

  it('shows an unsupported state when neither native HLS nor MSE is available', async () => {
    hls.supported = false
    const wrapper = mountDialog()
    await flushPromises()

    expect(wrapper.text()).toContain('当前浏览器不支持频道预览')
    expect(hls.loadSource).not.toHaveBeenCalled()
  })
})
