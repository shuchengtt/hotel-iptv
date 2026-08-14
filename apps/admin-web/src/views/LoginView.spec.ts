import type { AxiosRequestConfig, AxiosResponse } from 'axios'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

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

  it('显示统一的 IPTV 品牌图标', async () => {
    const router = createAppRouter()
    await router.push('/login')
    await router.isReady()
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus, router] },
    })

    expect(wrapper.get('[data-test="brand-logo"]').attributes('src')).toBe('/brand/iptv-logo.png')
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

  it('并发恢复会话复用同一个请求，完成后允许重新恢复', async () => {
    let sessionRequests = 0
    let firstSessionResolved = false
    let resolveSession!: (value: AxiosResponse) => void
    let rejectConcurrentSession: (() => void) | undefined
    const pendingSession = new Promise<AxiosResponse>((resolve) => {
      resolveSession = (value) => {
        firstSessionResolved = true
        resolve(value)
      }
    })
    http.defaults.adapter = async (config) => {
      sessionRequests += 1
      if (sessionRequests === 1) {
        return pendingSession
      }
      if (!firstSessionResolved) {
        return new Promise<AxiosResponse>((_resolve, reject) => {
          rejectConcurrentSession = () => reject({
            config,
            isAxiosError: true,
            response: response(config, 401, { detail: 'unauthorized' }),
          })
        })
      }
      return response(config, 200, {
        admin_id: 'admin-id-2',
        username: 'admin-2',
        csrf_token: 'csrf-secret-2',
      })
    }
    const auth = useAuthStore()

    const firstRestore = auth.restoreSession()
    const secondRestore = auth.restoreSession()
    await vi.waitFor(() => expect(sessionRequests).toBeGreaterThan(0))
    expect(sessionRequests).toBe(1)

    resolveSession(response({}, 200, {
      admin_id: 'admin-id',
      username: 'admin',
      csrf_token: 'csrf-secret',
    }))
    rejectConcurrentSession?.()
    await expect(Promise.all([firstRestore, secondRestore])).resolves.toEqual([true, true])
    expect(auth.admin?.username).toBe('admin')

    auth.clearSession()
    await expect(auth.restoreSession()).resolves.toBe(true)
    expect(sessionRequests).toBe(2)
    expect(auth.admin?.username).toBe('admin-2')
  })

  it('登录请求进行中忽略重复提交', async () => {
    let loginRequests = 0
    let resolveLogin!: (value: AxiosResponse) => void
    http.defaults.adapter = async (config) => {
      loginRequests += 1
      return new Promise<AxiosResponse>((resolve) => {
        resolveLogin = resolve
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

    await wrapper.get('[data-test="login-submit"]').trigger('click')
    await wrapper.get('[data-test="password"]').trigger('keyup.enter')
    expect(loginRequests).toBe(1)

    resolveLogin(response({}, 200, {
      admin_id: 'admin-id',
      username: 'admin',
      csrf_token: 'csrf-secret',
    }))
    await flushPromises()
  })

  it.each([
    ['/channels', '/channels'],
    ['/login', '/dashboard'],
    ['https://example.com/steal', '/dashboard'],
    ['/unknown', '/dashboard'],
  ])('登录后仅允许跳转到已知受保护内部路径 %s', async (redirect, expectedPath) => {
    http.defaults.adapter = async (config) => response(config, 200, {
      admin_id: 'admin-id',
      username: 'admin',
      csrf_token: 'csrf-secret',
    })
    const router = createAppRouter()
    await router.push({ path: '/login', query: { redirect } })
    await router.isReady()
    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus, router] },
    })
    await wrapper.get('[data-test="username"]').setValue('admin')
    await wrapper.get('[data-test="password"]').setValue('correct-password')

    await wrapper.get('[data-test="login-submit"]').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe(expectedPath)
  })

  it('变更请求携带内存 CSRF，任意 401 都清理会话', async () => {
    const observedConfigs: AxiosRequestConfig[] = []
    http.defaults.adapter = async (config) => {
      observedConfigs.push(config)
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

    await http.get('/draft/hotel')
    const getConfig = observedConfigs.at(-1)
    expect(getConfig?.withCredentials).toBe(true)
    expect(getConfig?.headers).not.toHaveProperty('X-CSRF-Token')

    await http.patch('/draft/hotel', { name: '酒店' })
    const patchConfig = observedConfigs.at(-1)
    expect(patchConfig?.withCredentials).toBe(true)
    expect(patchConfig?.headers).toMatchObject({
      'X-CSRF-Token': 'csrf-secret',
    })

    await expect(http.get('/forced-401')).rejects.toBeDefined()
    expect(auth.isAuthenticated).toBe(false)
    expect(auth.csrfToken).toBeNull()
  })
})
