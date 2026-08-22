import ElementPlus, { ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(), listChannels: vi.fn(), listAnnouncements: vi.fn(), listAssets: vi.fn(), listVodTitles: vi.fn(),
  createAnnouncement: vi.fn(), updateAnnouncement: vi.fn(), deleteAnnouncement: vi.fn(),
}))
vi.mock('@/api/admin', () => ({ adminApi: api }))

import AnnouncementsView from '@/views/AnnouncementsView.vue'

const base = {
  summary: '公告摘要', content: '公告正文', sortOrder: 1, enabled: true,
}
const announcements = [
  { ...base, id: 'future', title: '即将开始', startsAt: '2099-01-01T08:00:00+08:00', endsAt: '2099-01-02T08:00:00+08:00' },
  { ...base, id: 'active', title: '正在展示', startsAt: '2020-01-01T08:00:00+08:00', endsAt: '2099-01-01T08:00:00+08:00' },
  { ...base, id: 'ended', title: '已经结束', startsAt: '2020-01-01T08:00:00+08:00', endsAt: '2020-01-02T08:00:00+08:00' },
  { ...base, id: 'disabled', title: '已经停用', startsAt: '2020-01-01T08:00:00+08:00', endsAt: '2099-01-01T08:00:00+08:00', enabled: false },
]

function mountView() {
  return mount(AnnouncementsView, { attachTo: document.body, global: { plugins: [ElementPlus] } })
}

describe('AnnouncementsView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    api.getHotel.mockResolvedValue({ id: 'hotel', name: '酒店', logoAssetId: null, welcomeMessage: '欢迎', description: '', phone: '', address: '', galleryAssetIds: [] })
    api.listChannels.mockResolvedValue([])
    api.listAnnouncements.mockResolvedValue(structuredClone(announcements))
    api.listAssets.mockResolvedValue([])
    api.listVodTitles.mockResolvedValue([])
    api.createAnnouncement.mockImplementation(async (value) => ({ ...value, id: 'created' }))
    api.updateAnnouncement.mockImplementation(async (id, value) => ({ ...announcements.find((item) => item.id === id), ...value }))
    api.deleteAnnouncement.mockResolvedValue(undefined)
  })

  it('shows pending, active, ended and disabled statuses', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('未开始')
    expect(wrapper.text()).toContain('展示中')
    expect(wrapper.text()).toContain('已结束')
    expect(wrapper.text()).toContain('已停用')
  })

  it('requires content and rejects an end time not later than start time', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="add-announcement"]').trigger('click')
    await flushPromises()

    ;(document.querySelector('[data-testid="announcement-title"]') as HTMLInputElement).value = '新公告'
    ;(document.querySelector('[data-testid="announcement-title"]') as HTMLInputElement).dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="announcement-start"]') as HTMLInputElement).value = '2026-08-14T10:00'
    ;(document.querySelector('[data-testid="announcement-start"]') as HTMLInputElement).dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="announcement-end"]') as HTMLInputElement).value = '2026-08-14T09:00'
    ;(document.querySelector('[data-testid="announcement-end"]') as HTMLInputElement).dispatchEvent(new Event('input', { bubbles: true }))
    ;(document.querySelector('[data-testid="save-announcement"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(document.body.textContent).toContain('请输入公告正文')
    expect(document.body.textContent).toContain('结束时间必须晚于开始时间')
    expect(api.createAnnouncement).not.toHaveBeenCalled()
  })

  it('creates a scheduled announcement with explicit ISO timezone offset', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="add-announcement"]').trigger('click')
    await flushPromises()

    const values: Record<string, string> = {
      'announcement-title': '入住提醒', 'announcement-summary': '办理入住提醒',
      'announcement-content': '请携带有效身份证件办理入住。',
      'announcement-start': '2026-08-14T08:00', 'announcement-end': '2026-08-15T08:00',
    }
    for (const [testId, value] of Object.entries(values)) {
      const input = document.querySelector(`[data-testid="${testId}"]`) as HTMLInputElement
      input.value = value
      input.dispatchEvent(new Event('input', { bubbles: true }))
    }
    ;(document.querySelector('[data-testid="save-announcement"]') as HTMLButtonElement).click()
    await flushPromises()

    expect(api.createAnnouncement).toHaveBeenCalledWith(expect.objectContaining({
      title: '入住提醒', summary: '办理入住提醒', content: '请携带有效身份证件办理入住。',
    }))
    expect(api.createAnnouncement.mock.calls[0]?.[0].startsAt).toMatch(/T08:00:00[+-]\d{2}:\d{2}$/)
  })

  it('disables and deletes an announcement draft', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="toggle-active"]').trigger('click')
    await wrapper.get('[data-testid="delete-ended"]').trigger('click')
    await flushPromises()

    expect(api.updateAnnouncement).toHaveBeenCalledWith('active', { enabled: false })
    expect(api.deleteAnnouncement).toHaveBeenCalledWith('ended')
  })
})
