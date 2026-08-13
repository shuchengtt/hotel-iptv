<script setup lang="ts">
import { reactive, ref } from 'vue'
import { Lock, SwitchButton } from '@element-plus/icons-vue'
import { useRouter } from 'vue-router'

import { useAuthStore } from '@/stores/auth'
import PageHeader from '@/components/PageHeader.vue'

const auth = useAuthStore()
const router = useRouter()
const form = reactive({ currentPassword: '', newPassword: '', confirmation: '' })
const message = ref('')
const saving = ref(false)

async function changePassword(): Promise<void> {
  message.value = ''
  if (!form.currentPassword) { message.value = '请输入当前密码'; return }
  if (form.newPassword.length < 12) { message.value = '新密码至少需要 12 个字符'; return }
  if (form.newPassword !== form.confirmation) { message.value = '两次输入的新密码不一致'; return }
  saving.value = true
  try {
    await auth.changePassword(form.currentPassword, form.newPassword)
    await router.replace('/login')
  } finally {
    saving.value = false
  }
}

async function logout(): Promise<void> {
  await auth.logout()
  await router.replace('/login')
}
</script>

<template>
  <div class="account-page">
    <PageHeader title="账号安全" description="修改单一管理员账号密码或退出当前会话。" />
    <section class="account-panel">
      <div class="account-identity"><span>当前管理员</span><strong>{{ auth.admin?.username ?? '管理员' }}</strong></div>
      <form class="account-form" @submit.prevent="changePassword">
        <h2>修改密码</h2>
        <label class="field-row"><span>当前密码</span><input v-model="form.currentPassword" class="account-input" type="password" autocomplete="current-password" data-test="current-password" /></label>
        <label class="field-row"><span>新密码</span><input v-model="form.newPassword" class="account-input" type="password" autocomplete="new-password" data-test="new-password" /></label>
        <label class="field-row"><span>确认新密码</span><input v-model="form.confirmation" class="account-input" type="password" autocomplete="new-password" data-test="confirm-password" /></label>
        <div v-if="message" class="form-notice error-notice account-error" role="alert">{{ message }}</div>
        <el-button type="primary" native-type="submit" :loading="saving" data-testid="change-password"><el-icon><Lock /></el-icon>修改密码</el-button>
      </form>
      <div class="account-session"><div><strong>当前会话</strong><span>退出后需要重新输入管理员账号和密码。</span></div><el-button data-testid="logout" @click="logout"><el-icon><SwitchButton /></el-icon>退出登录</el-button></div>
    </section>
  </div>
</template>
