import type { AxiosRequestConfig, AxiosResponse } from 'axios'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'

import http from '@/api/http'
import { createAppRouter } from '@/router'
import { useAuthStore } from '@/stores/auth'
import LoginView from './LoginView.vue'

function response(
  config: AxiosRequestConfig,
  status: number,
  data: unknown,
): AxiosResponse {
  return {
    config: config as AxiosResponse['config'],
    data,
    headers: {},
    status,
    statusText: String(status),
  }
}

describe('管理端登录和会话边界', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  afterEach(() => {
    http.defaults.adapter = undefined
  })

  it('登录成功后仅在内存保存 CSRF，并进入仪表盘', async () => {
    let loginRequests = 0
    http.defaults.adapter = async (config) => {
      loginRequests += 1
      return response(config, 200, {
        admin_id: 'admin-id',
        username: 'admin',
        csrf_token: 'csrf-secret',
      })
    }
    const router = createAppRouter()
    await router.push('/login')
    await router.isReady()
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus, router] },
    })

    await wrapper.get('[data-test="username"]').setValue('admin')
    await wrapper.get('[data-test="password"]').setValue('correct-password')
    ;(wrapper.get('[data-test="login-submit"]').element as HTMLButtonElement).click()
    await flushPromises()

    const auth = useAuthStore()
    expect(router.currentRoute.value.path).toBe('/dashboard')
    expect(loginRequests).toBe(1)
    expect(auth.csrfToken).toBe('csrf-secret')
    expect(localStorage.length).toBe(0)
  })

  it('401 登录失败时显示简体中文凭据错误', async () => {
    http.defaults.adapter = async (config) =>
      Promise.reject({
        config,
        isAxiosError: true,
        response: response(config, 401, { detail: 'invalid credentials' }),
      })
    const router = createAppRouter()
    await router.push('/login')
    await router.isReady()
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus, router] },
    })

    await wrapper.get('[data-test="username"]').setValue('admin')
    await wrapper.get('[data-test="password"]').setValue('wrong-password')
    await wrapper.get('[data-test="login-submit"]').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('用户名或密码错误')
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('受保护路由先恢复会话，401 时回到登录页', async () => {
    http.defaults.adapter = async (config) =>
      Promise.reject({
        config,
        isAxiosError: true,
        response: response(config, 401, { detail: 'unauthorized' }),
      })
    const router = createAppRouter()

    await router.push('/channels')
    await router.isReady()

    expect(router.currentRoute.value.path).toBe('/login')
    expect(useAuthStore().isAuthenticated).toBe(false)
  })

  it('变更请求携带内存 CSRF，任意 401 都清理会话', async () => {
    const observedHeaders: Array<Record<string, unknown>> = []
    http.defaults.adapter = async (config) => {
      observedHeaders.push({ ...config.headers })
      if (config.url === '/auth/login') {
        return response(config, 200, {
          admin_id: 'admin-id',
          username: 'admin',
          csrf_token: 'csrf-secret',
        })
      }
      if (config.url === '/forced-401') {
        return Promise.reject({
          config,
          isAxiosError: true,
          response: response(config, 401, {}),
        })
      }
      return response(config, 204, undefined)
    }
    const auth = useAuthStore()
    await auth.login('admin', 'correct-password')

    await http.patch('/draft/hotel', { name: '酒店' })
    expect(observedHeaders.at(-1)).toMatchObject({
      'X-CSRF-Token': 'csrf-secret',
    })

    await expect(http.get('/forced-401')).rejects.toBeDefined()
    expect(auth.isAuthenticated).toBe(false)
    expect(auth.csrfToken).toBeNull()
  })
})
