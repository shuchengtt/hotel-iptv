import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(), listChannels: vi.fn(), listAnnouncements: vi.fn(), listAssets: vi.fn(),
  listVodTitles: vi.fn(), getVodStorageUsage: vi.fn(), updateVodTitle: vi.fn(),
  createVodTitle: vi.fn(), deleteVodTitle: vi.fn(), uploadVodEpisode: vi.fn(),
  updateVodEpisode: vi.fn(), deleteVodEpisode: vi.fn(),
}))
vi.mock('@/api/admin', () => ({ adminApi: api }))

import VodView from '@/views/VodView.vue'

const titles = [
  { id: 'movie-1', title: '本地电影', category: 'movie', coverAssetId: null, introduction: '', sortOrder: 1, enabled: true, episodes: [], createdAt: 'now', updatedAt: 'now' },
  { id: 'series-1', title: '演示剧集', category: 'tv_series', coverAssetId: null, introduction: '', sortOrder: 2, enabled: false, episodes: [], createdAt: 'now', updatedAt: 'now' },
]

describe('VodView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    api.getHotel.mockResolvedValue({ id: 'hotel', name: '酒店', logoAssetId: null, welcomeMessage: '', description: '', phone: '', address: '', galleryAssetIds: [] })
    api.listChannels.mockResolvedValue([])
    api.listAnnouncements.mockResolvedValue([])
    api.listAssets.mockResolvedValue([])
    api.listVodTitles.mockResolvedValue(structuredClone(titles))
    api.getVodStorageUsage.mockResolvedValue({ usedBytes: 4096, episodeCount: 0 })
    api.updateVodTitle.mockImplementation(async (id, patch) => ({ ...titles.find((item) => item.id === id), ...patch }))
    api.deleteVodTitle.mockResolvedValue(undefined)
  })

  it('shows category labels, filters the catalog and toggles enabled state', async () => {
    const wrapper = mount(VodView, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.text()).toContain('电影')
    expect(wrapper.text()).toContain('电视剧')
    expect(wrapper.text()).toContain('4 KB')

    await wrapper.get('[data-testid="vod-search"]').setValue('剧集')
    expect(wrapper.text()).not.toContain('本地电影')
    expect(wrapper.text()).toContain('演示剧集')

    await wrapper.get('[data-testid="toggle-series-1"]').trigger('click')
    await flushPromises()
    expect(api.updateVodTitle).toHaveBeenCalledWith('series-1', { enabled: true })
  })

  it('renders the server conflict message when deletion is guarded', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const showError = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    api.deleteVodTitle.mockRejectedValue({ response: { data: { detail: '请先停用资源并统一发布后再删除' } } })
    const wrapper = mount(VodView, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()

    await wrapper.get('[data-testid="delete-movie-1"]').trigger('click')
    await flushPromises()
    expect(showError).toHaveBeenCalledWith('请先停用资源并统一发布后再删除')
  })
})
