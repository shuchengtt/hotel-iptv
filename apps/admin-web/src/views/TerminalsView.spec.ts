import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ listTerminals: vi.fn() }))
vi.mock('@/api/admin', () => ({ adminApi: api }))
import TerminalsView from '@/views/TerminalsView.vue'

describe('TerminalsView', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    api.listTerminals.mockResolvedValue([
      { deviceId: 'device-1', installationId: 'room-0801', ipAddress: '192.168.1.81', androidVersion: '12', appVersion: '1.0.0', currentChannelId: 'channel-1', configurationVersion: 2, lastSeenAt: '2026-08-13T10:00:00+08:00', online: true },
      { deviceId: 'device-2', installationId: 'room-0802', ipAddress: '192.168.1.82', androidVersion: '11', appVersion: '0.9.0', currentChannelId: null, configurationVersion: 1, lastSeenAt: '2026-08-12T10:00:00+08:00', online: false },
    ])
  })

  it('renders registered and online totals with terminal versions and last-seen time', async () => {
    const wrapper = mount(TerminalsView, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    expect(wrapper.text()).toContain('已注册2')
    expect(wrapper.text()).toContain('在线1')
    expect(wrapper.text()).toContain('1.0.0')
    expect(wrapper.text()).toContain('配置版本 2')
    expect(wrapper.text()).toContain('room-0802')
    wrapper.unmount()
  })

  it('refreshes terminals manually', async () => {
    const wrapper = mount(TerminalsView, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    await wrapper.get('[data-testid="refresh-terminals"]').trigger('click')
    await flushPromises()
    expect(api.listTerminals).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })
})
