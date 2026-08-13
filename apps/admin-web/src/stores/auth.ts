import axios from 'axios'
import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import http, { configureHttpAuth } from '@/api/http'

interface SessionResponse {
  admin_id: string
  username: string
  csrf_token: string
}

interface AdminIdentity {
  id: string
  username: string
}

export const useAuthStore = defineStore('auth', () => {
  const admin = ref<AdminIdentity | null>(null)
  const csrfToken = ref<string | null>(null)
  const restoring = ref(false)

  const isAuthenticated = computed(() => admin.value !== null)

  function applySession(session: SessionResponse): void {
    admin.value = {
      id: session.admin_id,
      username: session.username,
    }
    csrfToken.value = session.csrf_token
  }

  function clearSession(): void {
    admin.value = null
    csrfToken.value = null
  }

  configureHttpAuth(() => csrfToken.value, clearSession)

  async function login(username: string, password: string): Promise<void> {
    const { data } = await http.post<SessionResponse>('/auth/login', {
      username,
      password,
    })
    applySession(data)
  }

  async function restoreSession(): Promise<boolean> {
    if (isAuthenticated.value) {
      return true
    }

    restoring.value = true
    try {
      const { data } = await http.get<SessionResponse>('/auth/session')
      applySession(data)
      return true
    } catch (error: unknown) {
      clearSession()
      if (axios.isAxiosError(error) && error.response?.status === 401) {
        return false
      }
      throw error
    } finally {
      restoring.value = false
    }
  }

  return {
    admin,
    csrfToken,
    isAuthenticated,
    restoring,
    clearSession,
    login,
    restoreSession,
  }
})
