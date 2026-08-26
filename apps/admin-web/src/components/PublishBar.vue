<script setup lang="ts">
import axios from 'axios'
import { computed, onMounted, ref } from 'vue'
import { CircleCheck, UploadFilled, Warning } from '@element-plus/icons-vue'
import { ElMessageBox } from 'element-plus'

import { adminApi } from '@/api/admin'
import { useDraftStore } from '@/stores/draft'

const draftStore = useDraftStore()
const publishing = ref(false)
const currentVersion = ref<number | null>(null)
const publishedVersion = ref<number | null>(null)
const errorMessage = ref('')

const labels = {
  hotel: '酒店信息',
  channels: '频道配置',
  announcements: '公告内容',
  vod: '本地资源',
} as const
const dirtyLabels = computed(() => draftStore.dirtySections.map((section) => labels[section]))

async function loadCurrent(): Promise<void> {
  try {
    currentVersion.value = (await adminApi.getCurrentPublishedVersion()).version
  } catch (error) {
    if (!axios.isAxiosError(error) || error.response?.status !== 404) throw error
    currentVersion.value = null
  }
}

function safeError(error: unknown): string {
  const candidate = error as { response?: { data?: { detail?: unknown } }; message?: string }
  const detail = candidate.response?.data?.detail
  if (typeof detail === 'string') return detail
  if (detail && typeof detail === 'object' && 'message' in detail) {
    const message = (detail as { message?: unknown }).message
    if (typeof message === 'string') return message
  }
  return '发布失败，请检查频道信号源与配置后重试'
}

async function publish(): Promise<void> {
  if (publishing.value || dirtyLabels.value.length === 0) return
  try {
    await ElMessageBox.confirm(
      `确认发布以下草稿：${dirtyLabels.value.join('、')}？发布完成后将主动通知终端。`,
      '统一发布配置',
      { confirmButtonText: '确认发布', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }

  publishing.value = true
  errorMessage.value = ''
  publishedVersion.value = null
  try {
    const result = await adminApi.publish()
    currentVersion.value = result.version
    publishedVersion.value = result.version
    draftStore.markPublished()
  } catch (error) {
    errorMessage.value = safeError(error)
  } finally {
    publishing.value = false
  }
}

onMounted(async () => {
  if (!draftStore.loaded) await draftStore.loadDraft()
  await loadCurrent()
})
</script>

<template>
  <aside class="publish-bar" aria-label="统一发布">
    <div class="publish-state">
      <el-icon v-if="errorMessage" class="publish-error-icon"><Warning /></el-icon>
      <el-icon v-else-if="publishedVersion" class="publish-success-icon"><CircleCheck /></el-icon>
      <el-icon v-else><UploadFilled /></el-icon>
      <div>
        <strong v-if="publishedVersion">版本 {{ publishedVersion }} 已发布</strong>
        <strong v-else-if="dirtyLabels.length">草稿变更：{{ dirtyLabels.length }} 项待发布</strong>
        <strong v-else>当前草稿与发布状态一致</strong>
        <span v-if="errorMessage" class="publish-error">{{ errorMessage }}</span>
        <span>当前版本 {{ currentVersion ?? '暂无' }}（已发布）<template v-if="dirtyLabels.length"> · {{ dirtyLabels.join('、') }}</template></span>
      </div>
    </div>

    <div v-if="publishing" class="publish-progress" role="status">
      <span class="active">校验配置</span>
      <span>检测信号源</span>
      <span>切换直播流</span>
      <span>通知终端</span>
    </div>

    <el-button
      type="primary"
      :loading="publishing"
      :disabled="dirtyLabels.length === 0 || publishing"
      data-testid="publish-button"
      @click="publish"
    >
      <span class="publish-button-copy"><strong>统一发布</strong><small v-if="dirtyLabels.length">配置将主动推送至终端</small></span>
    </el-button>
  </aside>
</template>
