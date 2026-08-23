import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ getRecordingManifest: vi.fn() }))
vi.mock('@/api/admin', () => ({ adminApi: api }))
import RecordingPreviewDialog from '@/components/RecordingPreviewDialog.vue'

const channel = {
  channelId: 'channel-1', number: 1, name: '新闻频道', recorderState: 'synced', earliest: null,
  latest: null, playableSeconds: 1800, gapCount: 0, lastWrite: null, ranges: [], gaps: [],
}

function mountDialog(storageState = 'normal') {
  return mount(RecordingPreviewDialog, {
    attachTo: document.body,
    props: { modelValue: true, channel, start: '2026-08-24T00:00:00Z', storageState },
    global: { plugins: [ElementPlus] },
  })
}

describe('RecordingPreviewDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    api.getRecordingManifest.mockResolvedValue({
      blocks: [{ start: '2026-08-24T00:00:00Z', durationSeconds: 1800, url: '/playback/get?path=live/news' }],
    })
    vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => undefined)
  })

  it('loads the first same-origin MP4 block into a stable video surface', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    const video = document.querySelector('[data-testid="recording-preview-video"]') as HTMLVideoElement

    expect(api.getRecordingManifest).toHaveBeenCalledWith('channel-1', '2026-08-24T00:00:00Z')
    expect(video.getAttribute('src')).toBe('/playback/get?path=live/news')
    expect(wrapper.find('.recording-preview-surface').exists()).toBe(true)
  })

  it.each([
    ['offline', '录像磁盘离线'],
    ['RECORDER_UNAVAILABLE', '录像服务暂不可用'],
    ['NO_RECORDING', '该频道暂无录像'],
    ['TIME_EXPIRED', '所选时间已过期'],
    ['RECORDING_GAP', '所选时间段无录像'],
  ])('renders the distinct %s preview failure', async (code, message) => {
    if (code === 'offline') api.getRecordingManifest.mockClear()
    else api.getRecordingManifest.mockRejectedValue({ response: { data: { detail: { code, message } } } })
    const wrapper = mountDialog(code === 'offline' ? 'offline' : 'normal')
    await flushPromises()

    expect(wrapper.text()).toContain(message)
  })

  it('reports a media load failure after a successful manifest response', async () => {
    mountDialog()
    await flushPromises()
    const video = document.querySelector('[data-testid="recording-preview-video"]') as HTMLVideoElement
    video.dispatchEvent(new Event('error'))
    await flushPromises()
    expect(document.body.textContent).toContain('媒体加载失败')
  })
})
