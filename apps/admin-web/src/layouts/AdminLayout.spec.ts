import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'

import AdminLayout from '@/layouts/AdminLayout.vue'

describe('AdminLayout', () => {
  it('groups navigation around hotel operations and shows the current operator', () => {
    const wrapper = shallowMount(AdminLayout, {
      global: {
        mocks: { $route: { meta: { title: '频道管理' } } },
        stubs: {
          RouterLink: { template: '<a><slot /></a>' },
          RouterView: true,
          PublishBar: true,
          ElIcon: { template: '<span><slot /></span>' },
        },
      },
    })

    expect(wrapper.text()).toContain('运行状态')
    expect(wrapper.text()).toContain('频道与内容')
    expect(wrapper.text()).toContain('运维与监控')
    expect(wrapper.text()).toContain('系统管理')
    expect(wrapper.text()).toContain('操作员：管理员')
  })
})
