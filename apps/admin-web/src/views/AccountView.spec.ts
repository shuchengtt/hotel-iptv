import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const http = vi.hoisted(() => ({ post: vi.fn(), get: vi.fn() }))
const router = vi.hoisted(() => ({ replace: vi.fn() }))
vi.mock('@/api/http', () => ({ default: http, configureHttpAuth: vi.fn() }))
vi.mock('vue-router', async (importOriginal) => ({ ...(await importOriginal()), useRouter: () => router }))
import AccountView from '@/views/AccountView.vue'
import { useAuthStore } from '@/stores/auth'

describe('AccountView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    http.post.mockResolvedValue({ data: undefined })
  })

  it('requires matching new-password confirmation', async () => {
    const wrapper = mount(AccountView, { global: { plugins: [ElementPlus] } })
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('CurrentPassword!')
    await inputs[1]!.setValue('NewPassword123!')
    await inputs[2]!.setValue('DifferentPassword!')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('两次输入的新密码不一致')
    expect(http.post).not.toHaveBeenCalled()
  })

  it('changes password, invalidates the session and returns to login', async () => {
    const auth = useAuthStore()
    auth.$patch({ admin: { id: 'admin-1', username: 'admin' }, csrfToken: 'csrf' })
    const wrapper = mount(AccountView, { global: { plugins: [ElementPlus] } })
    const inputs = wrapper.findAll('input')
    await inputs[0]!.setValue('CurrentPassword!')
    await inputs[1]!.setValue('NewPassword123!')
    await inputs[2]!.setValue('NewPassword123!')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith('/auth/password', { current_password: 'CurrentPassword!', new_password: 'NewPassword123!' })
    expect(auth.isAuthenticated).toBe(false)
    expect(router.replace).toHaveBeenCalledWith('/login')
  })

  it('logs out and returns to login', async () => {
    const wrapper = mount(AccountView, { global: { plugins: [ElementPlus] } })
    await wrapper.get('[data-testid="logout"]').trigger('click')
    await flushPromises()
    expect(http.post).toHaveBeenCalledWith('/auth/logout')
    expect(router.replace).toHaveBeenCalledWith('/login')
  })

  it('keeps the current session when password change is rejected', async () => {
    const auth = useAuthStore()
    auth.$patch({ admin: { id: 'admin-1', username: 'admin' }, csrfToken: 'csrf' })
    http.post.mockRejectedValueOnce(new Error('current password rejected'))

    await expect(auth.changePassword('wrong-password', 'NewPassword123!')).rejects.toThrow()

    expect(auth.isAuthenticated).toBe(true)
  })
})
