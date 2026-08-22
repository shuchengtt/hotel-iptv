import ElementPlus, { ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(), listChannels: vi.fn(), listAnnouncements: vi.fn(), listAssets: vi.fn(), listVodTitles: vi.fn(),
  getCurrentPublishedVersion: vi.fn(), publish: vi.fn(),
}))
vi.mock('@/api/admin', () => ({ adminApi: api }))

import PublishBar from '@/components/PublishBar.vue'
import { useDraftStore } from '@/stores/draft'

const hotel = { id: 'hotel', name: '酒店', logoAssetId: null, welcomeMessage: '欢迎', description: '', phone: '', address: '', galleryAssetIds: [] }

async function readyStore() {
  const store = useDraftStore()
  await store.loadDraft()
  store.editHotel({ name: '修改后的酒店' })
  return store
}

describe('PublishBar', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    api.getHotel.mockResolvedValue(structuredClone(hotel))
    api.listChannels.mockResolvedValue([])
    api.listAnnouncements.mockResolvedValue([])
    api.listAssets.mockResolvedValue([])
    api.listVodTitles.mockResolvedValue([])
    api.getCurrentPublishedVersion.mockResolvedValue({ id: 'version-1', version: 1, createdAt: '2026-08-13T08:00:00+08:00', publicPayload: { hotel: null, channels: [], announcements: [] } })
  })

  it('shows dirty sections and blocks concurrent publish clicks', async () => {
    const store = await readyStore()
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    let resolvePublish!: (value: unknown) => void
    api.publish.mockReturnValue(new Promise((resolve) => { resolvePublish = resolve }))
    const wrapper = mount(PublishBar, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    expect(wrapper.text()).toContain('酒店信息')
    await wrapper.get('[data-testid="publish-button"]').trigger('click')
    await wrapper.get('[data-testid="publish-button"]').trigger('click')
    expect(api.publish).toHaveBeenCalledOnce()
    expect(wrapper.text()).toContain('校验配置')

    resolvePublish({ id: 'version-2', version: 2, createdAt: 'now', jobId: 'job-2' })
    await flushPromises()
    expect(store.dirtySections).toEqual([])
    expect(wrapper.text()).toContain('版本 2')
  })

  it('preserves draft and previous version when publish fails', async () => {
    const store = await readyStore()
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    api.publish.mockRejectedValue({ response: { data: { detail: '信号源检测失败' } } })
    const wrapper = mount(PublishBar, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    await wrapper.get('[data-testid="publish-button"]').trigger('click')
    await flushPromises()

    expect(store.dirtySections).toEqual(['hotel'])
    expect(wrapper.text()).toContain('当前版本 1')
    expect(wrapper.text()).toContain('信号源检测失败')
  })
})
