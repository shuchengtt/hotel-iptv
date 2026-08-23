import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'

import RecordingTimePicker from '@/components/RecordingTimePicker.vue'

describe('RecordingTimePicker', () => {
  it('allows only individual playable minutes across the Shanghai yesterday/today boundary', async () => {
    const wrapper = mount(RecordingTimePicker, {
      props: {
        modelValue: null,
        ranges: [{ start: '2026-08-23T15:58:00Z', end: '2026-08-23T16:02:00Z' }],
      },
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()

    const date = wrapper.get('[data-testid="recording-date"]')
    const hour = wrapper.get('[data-testid="recording-hour"]')
    const minute = wrapper.get('[data-testid="recording-minute"]')
    expect(date.attributes('aria-label')).toBe('录像日期')
    expect(hour.attributes('aria-label')).toBe('录像小时')
    expect(minute.attributes('aria-label')).toBe('录像分钟')
    expect(date.text()).toContain('2026-08-23')
    expect(date.text()).toContain('2026-08-24')
    await wrapper.get('[data-testid="recording-date"]').setValue('2026-08-24')
    await wrapper.get('[data-testid="recording-hour"]').setValue('00')
    await flushPromises()

    expect(minute.find('option[value="00"]').attributes('disabled')).toBeUndefined()
    expect(minute.find('option[value="02"]').attributes('disabled')).toBeDefined()
    await minute.setValue('01')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual(['2026-08-23T16:01:00Z'])
  })
})
