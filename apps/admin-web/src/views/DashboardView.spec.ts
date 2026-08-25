import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ getRuntimeSummary: vi.fn(), listRuntimeStreams: vi.fn(), listRuntimeLogs: vi.fn() }))
vi.mock('@/api/admin', () => ({ adminApi: api }))
import DashboardView from '@/views/DashboardView.vue'

const summary = {
  channels: { total: 8, running: 6, reconnecting: 1, error: 1 }, paths: { total: 8, ready: 7 },
  rtspSessions: { total: 100, publishers: 8, readers: 92 }, aggregateBitrateBps: 400_000_000,
  terminals: { total: 100, online: 96 }, recentErrors: [], generatedAt: '2026-08-13T10:00:00+08:00',
}
const streams = [{ channelId: 'channel-1', number: 1, name: 'CCTV-1', mediaPath: '/live/cctv-1', state: 'reconnecting', retryCount: 3, lastError: 'rtsp://admin:password@camera.local/live?token=secret 连接失败', lastStartedAt: '2026-08-13T10:00:00+08:00', pathReady: false, publishers: 1, readers: 12, processingProfile: 'copy', inputVideoCodec: 'h264', inputAudioCodec: 'aac', outputVideoCodec: 'h264', outputAudioCodec: 'aac', width: 1920, height: 1080, frameRate: 25, bitrateBps: 4_128_000, gopSeconds: 2.4, avOffsetMs: 140, hlsReady: false, recentLog: '[mpegts] DTS out of order' }]

describe('DashboardView', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    api.getRuntimeSummary.mockResolvedValue(structuredClone(summary))
    api.listRuntimeStreams.mockResolvedValue(structuredClone(streams))
    api.listRuntimeLogs.mockResolvedValue({ items: [], nextCursor: null })
  })

  it('renders runtime totals, stream retries and redacted diagnostics', async () => {
    const wrapper = mount(DashboardView, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    expect(wrapper.text()).toContain('运行频道6 / 8')
    expect(wrapper.text()).toContain('RTSP 会话100')
    expect(wrapper.text()).toContain('重试 3 次')
    expect(wrapper.text()).toContain('连接失败')
    expect(wrapper.text()).not.toContain('password')
    expect(wrapper.text()).not.toContain('secret')
    expect(wrapper.text()).toContain('1920 × 1080 · H.264/AAC · 原码转封装')
    wrapper.unmount()
  })

  it('opens one stream detail drawer with bounded FFmpeg evidence', async () => {
    const wrapper = mount(DashboardView, { global: { plugins: [ElementPlus] }, attachTo: document.body })
    await flushPromises()

    await wrapper.get('[data-testid="stream-detail-channel-1"]').trigger('click')
    await flushPromises()

    expect(document.body.textContent).toContain('FFmpeg 最近日志')
    expect(document.body.textContent).toContain('DTS out of order')
    expect(document.body.textContent).toContain('音画同步偏差 140 ms')
    wrapper.unmount()
  })

  it('supports manual refresh and visible-only polling', async () => {
    const wrapper = mount(DashboardView, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    await wrapper.get('[data-testid="refresh-dashboard"]').trigger('click')
    await flushPromises()
    expect(api.getRuntimeSummary).toHaveBeenCalledTimes(2)

    await vi.advanceTimersByTimeAsync(10_000)
    expect(api.getRuntimeSummary).toHaveBeenCalledTimes(3)
    Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'hidden' })
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(20_000)
    expect(api.getRuntimeSummary).toHaveBeenCalledTimes(3)
    wrapper.unmount()
  })
})
