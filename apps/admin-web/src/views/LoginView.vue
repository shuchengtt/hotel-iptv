<script setup lang="ts">
import axios from 'axios'
import { ref } from 'vue'
import { Lock, User } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'

import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const errorMessage = ref('')
const submitting = ref(false)

function getSafeRedirect(): string {
  const redirect = route.query.redirect
  if (typeof redirect !== 'string' || !redirect.startsWith('/') || redirect.startsWith('//')) {
    return '/dashboard'
  }

  const target = router.resolve(redirect)
  return target.matched.some((record) => record.meta.requiresAuth)
    ? target.fullPath
    : '/dashboard'
}

async function submit(): Promise<void> {
  if (submitting.value) {
    return
  }

  if (!username.value.trim() || !password.value) {
    errorMessage.value = '请输入用户名和密码'
    return
  }

  errorMessage.value = ''
  submitting.value = true
  try {
    await auth.login(username.value.trim(), password.value)
    await router.replace(getSafeRedirect())
  } catch (error: unknown) {
    if (axios.isAxiosError(error) && error.response?.status === 401) {
      errorMessage.value = '用户名或密码错误'
    } else if (axios.isAxiosError(error) && error.response?.status === 423) {
      errorMessage.value = '管理员账号已锁定，请稍后再试'
    } else {
      errorMessage.value = '登录服务暂时不可用'
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <main class="login-page">
    <section class="login-panel" aria-labelledby="login-title">
      <div class="login-heading">
        <img
          class="brand-mark"
          src="/brand/iptv-logo.png"
          alt=""
          aria-hidden="true"
          data-test="brand-logo"
        >
        <div>
          <h1 id="login-title">酒店 IPTV 管理端</h1>
          <p>单酒店内容与直播运维</p>
        </div>
      </div>

      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="用户名">
          <el-input
            v-model="username"
            data-test="username"
            autocomplete="username"
            :prefix-icon="User"
            placeholder="请输入管理员用户名"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="password"
            data-test="password"
            type="password"
            autocomplete="current-password"
            :prefix-icon="Lock"
            placeholder="请输入密码"
            show-password
            @keyup.enter="submit"
          />
        </el-form-item>
        <p v-if="errorMessage" class="login-error" role="alert">
          {{ errorMessage }}
        </p>
        <el-button
          class="login-submit"
          data-test="login-submit"
          type="primary"
          native-type="button"
          :loading="submitting"
          @click="submit"
        >
          登录管理端
        </el-button>
      </el-form>
    </section>
  </main>
</template>
