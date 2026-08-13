import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ listPublishHistory: vi.fn() }))
vi.mock('@/api/admin', () => ({ adminApi: api }))

import PublishHistoryView from '@/views/PublishHistoryView.vue'

describe('PublishHistoryView', () => {
  beforeEach(() => {
    api.listPublishHistory.mockResolvedValue([
      { id: 'job-2', actorAdminId: 'admin-1', status: 'succeeded', version: 2, message: '配置发布成功', createdAt: '2026-08-13T10:00:00+08:00' },
      { id: 'job-1', actorAdminId: 'admin-1', status: 'failed', version: null, message: '信号源检测失败', createdAt: '2026-08-13T09:00:00+08:00' },
    ])
  })

  it('renders publish audit history from runtime logs', async () => {
    const wrapper = mount(PublishHistoryView, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    expect(api.listPublishHistory).toHaveBeenCalledOnce()
    expect(wrapper.text()).toContain('版本 2')
    expect(wrapper.text()).toContain('发布成功')
    expect(wrapper.text()).toContain('发布失败')
    expect(wrapper.text()).toContain('信号源检测失败')
  })
})
