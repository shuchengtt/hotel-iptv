import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'

import VodPreviewDialog from '@/components/VodPreviewDialog.vue'

const episode = {
  id: 'episode-1', titleId: 'title-1', episodeNumber: 1, name: '第一集',
  mediaUrl: '/vod-media/episode.mp4', originalFilename: 'episode.mp4',
  contentType: 'video/mp4', sizeBytes: 1024, durationMs: 60_000,
  width: 1920, height: 1080, videoCodec: 'h264' as const, audioCodec: 'aac' as const,
  sortOrder: 1, enabled: true, createdAt: 'now', updatedAt: 'now',
}

describe('VodPreviewDialog', () => {
  it('releases the video element on close and binds the current URL on reopen', async () => {
    const pause = vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => undefined)
    const load = vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => undefined)
    const wrapper = mount(VodPreviewDialog, {
      attachTo: document.body,
      props: { modelValue: true, title: '演示电影', episode },
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()
    const video = document.querySelector('[data-testid="vod-preview-video"]') as HTMLVideoElement
    expect(video.getAttribute('src')).toBe('/vod-media/episode.mp4')

    await wrapper.setProps({ modelValue: false })
    await flushPromises()
    expect(pause).toHaveBeenCalled()
    expect(video.hasAttribute('src')).toBe(false)
    expect(load).toHaveBeenCalled()

    await wrapper.setProps({ modelValue: true })
    await flushPromises()
    expect(video.getAttribute('src')).toBe('/vod-media/episode.mp4')
  })
})
