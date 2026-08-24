import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getRecordingOverview: vi.fn(), listRecordingChannels: vi.fn(), cleanupRecordings: vi.fn(),
}))
vi.mock('@/api/admin', () => ({ adminApi: api }))
import RecordingsView from '@/views/RecordingsView.vue'

const overview = {
  state: 'normal', retentionHours: 12, totalBytes: 1_073_741_824, usedBytes: 536_870_912,
  freeBytes: 536_870_912, pauseThresholdBytes: 107_374_182, estimatedWritableSeconds: 3600,
  recorder: { state: 'synced', lastError: null }, alert: null, serviceError: null,
}
const channels = {
  serviceError: null,
  items: [
    {
      channelId: 'channel-2', number: 2, name: '体育频道', recorderState: 'synced',
      earliest: '2026-08-23T15:58:00Z', latest: '2026-08-23T16:05:00Z', playableSeconds: 420,
      gapCount: 1, lastWrite: '2026-08-23T16:04:00Z',
      ranges: [{ start: '2026-08-23T15:58:00Z', end: '2026-08-23T16:05:00Z' }],
      gaps: [{ start: '2026-08-23T15:59:00Z', end: '2026-08-23T16:00:00Z' }],
    },
    {
      channelId: 'channel-1', number: 1, name: '新闻频道', recorderState: 'synced',
      earliest: null, latest: null, playableSeconds: 0, gapCount: 0, lastWrite: null, ranges: [], gaps: [],
    },
  ],
}

function mountView() {
  return mount(RecordingsView, { attachTo: document.body, global: { plugins: [ElementPlus] } })
}

describe('RecordingsView', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'visible' })
    vi.clearAllMocks()
    api.getRecordingOverview.mockResolvedValue(structuredClone(overview))
    api.listRecordingChannels.mockResolvedValue(structuredClone(channels))
    api.cleanupRecordings.mockResolvedValue({ deletedCount: 2, skippedActiveCount: 1, reclaimedBytes: 4096 })
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it.each([
    ['normal', '录像正常'], ['offline', '磁盘离线'], ['paused', '录像已暂停'], ['error', '服务异常'],
  ])('renders the %s capacity summary', async (state, label) => {
    api.getRecordingOverview.mockResolvedValue({ ...overview, state })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain(label)
    expect(wrapper.text()).toContain('512 MB / 1 GB')
    wrapper.unmount()
  })

  it('orders channels deterministically and exposes unavailable range information', async () => {
    const wrapper = mountView()
    await flushPromises()
    const rows = wrapper.findAll('[data-testid^="recording-row-"]')
    expect(rows.map((row) => row.attributes('data-testid'))).toEqual(['recording-row-channel-1', 'recording-row-channel-2'])
    expect(wrapper.text()).toContain('存在 1 段不可播放区间')
    wrapper.unmount()
  })

  it('uses native table semantics with named column headers', async () => {
    const wrapper = mountView()
    await flushPromises()

    const table = wrapper.get('table[aria-label="频道录像状态"]')
    expect(table.findAll('thead th[scope="col"]').map((header) => header.text())).toEqual([
      '频道', '录像状态', '可播放时长', '时间选择', '操作',
    ])
    expect(table.findAll('tbody tr')).toHaveLength(2)
    wrapper.unmount()
  })

  it('cleans selected channels without coupling scope to preview time', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="select-recording-channel-2"]').trigger('click')
    await wrapper.get('[data-testid="cleanup-recordings"]').trigger('click')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      expect.stringContaining('体育频道'), '清理录像', expect.any(Object),
    )
    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      expect.stringContaining('未指定'), '清理录像', expect.any(Object),
    )
    expect(api.cleanupRecordings).toHaveBeenCalledWith({ channelIds: ['channel-2'] })
    expect(api.getRecordingOverview).toHaveBeenCalledTimes(2)
    expect(api.listRecordingChannels).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('cleans all channels before an operator-selected Shanghai cutoff', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="cleanup-cutoff"]').setValue('2026-08-24T00:00')
    await wrapper.get('[data-testid="cleanup-recordings"]').trigger('click')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      expect.stringContaining('全部已发布频道'), '清理录像', expect.any(Object),
    )
    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      expect.stringContaining('2026-08-24 00:00（中国标准时间）'), '清理录像', expect.any(Object),
    )
    expect(api.cleanupRecordings).toHaveBeenCalledWith({ cutoff: '2026-08-23T16:00:00Z' })
    wrapper.unmount()
  })

  it('confirms exact selected channel names and the selected Shanghai cutoff', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="select-recording-channel-2"]').trigger('click')
    await wrapper.get('[data-testid="cleanup-cutoff"]').setValue('2026-08-24T00:00')
    await wrapper.get('[data-testid="cleanup-recordings"]').trigger('click')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      expect.stringContaining('体育频道'), '清理录像', expect.any(Object),
    )
    expect(ElMessageBox.confirm).toHaveBeenCalledWith(
      expect.stringContaining('2026-08-24 00:00（中国标准时间）'), '清理录像', expect.any(Object),
    )
    expect(api.cleanupRecordings).toHaveBeenCalledWith({ channelIds: ['channel-2'], cutoff: '2026-08-23T16:00:00Z' })
    wrapper.unmount()
  })

  it('disables cleanup when the explicit cutoff is outside the recorded window', async () => {
    const wrapper = mountView()
    await flushPromises()

    const cutoff = wrapper.get('[data-testid="cleanup-cutoff"]')
    await cutoff.setValue('2026-08-24T00:06')

    expect(wrapper.get('[data-testid="cleanup-recordings"]').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('截止时间须在可清理录像范围内')
    wrapper.unmount()
  })

  it('requires a cleanup scope and rejects a future cutoff', async () => {
    vi.setSystemTime(new Date('2026-08-24T00:30:00Z'))
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.get('[data-testid="cleanup-recordings"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[data-testid="cleanup-cutoff"]').setValue('2026-08-24T09:00')

    expect(wrapper.get('[data-testid="cleanup-recordings"]').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('截止时间不能晚于当前时间')
    wrapper.unmount()
  })

  it('prevents duplicate cleanup while in flight and resets the loading state afterwards', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    let resolveCleanup: ((value: { deletedCount: number; skippedActiveCount: number; reclaimedBytes: number }) => void) | undefined
    api.cleanupRecordings.mockImplementationOnce(() => new Promise((resolve) => { resolveCleanup = resolve }))
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="select-recording-channel-2"]').trigger('click')
    const cleanupButton = wrapper.get('[data-testid="cleanup-recordings"]')
    await cleanupButton.trigger('click')
    await cleanupButton.trigger('click')
    await flushPromises()

    expect(api.cleanupRecordings).toHaveBeenCalledTimes(1)
    expect(cleanupButton.classes()).toContain('is-loading')
    expect(cleanupButton.attributes('disabled')).toBeDefined()

    resolveCleanup?.({ deletedCount: 2, skippedActiveCount: 1, reclaimedBytes: 4096 })
    await flushPromises()
    expect(cleanupButton.classes()).not.toContain('is-loading')
    expect(cleanupButton.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('reports a cleanup failure to operators and resets the cleanup state', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    api.cleanupRecordings.mockRejectedValueOnce({ response: { data: { detail: '录像存储服务不可用' } } })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="select-recording-channel-2"]').trigger('click')
    const cleanupButton = wrapper.get('[data-testid="cleanup-recordings"]')
    await cleanupButton.trigger('click')
    await flushPromises()

    expect(error).toHaveBeenCalledWith('清理录像失败：录像存储服务不可用')
    expect(cleanupButton.classes()).not.toContain('is-loading')
    expect(cleanupButton.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('renders normalized capacity failures as a service warning', async () => {
    api.getRecordingOverview.mockResolvedValue({
      ...overview, state: 'error', alert: '服务异常', serviceError: '录像容量状态异常，已按服务异常处理',
    })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('服务异常')
    expect(wrapper.text()).toContain('录像容量状态异常，已按服务异常处理')
    wrapper.unmount()
  })

  it('stops polling while the document is hidden', async () => {
    const wrapper = mountView()
    await flushPromises()
    await vi.advanceTimersByTimeAsync(10_000)
    expect(api.getRecordingOverview).toHaveBeenCalledTimes(2)
    Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'hidden' })
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(20_000)
    expect(api.getRecordingOverview).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })
})
