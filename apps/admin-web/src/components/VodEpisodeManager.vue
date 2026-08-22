<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { Delete, VideoPlay } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { useDraftStore } from '@/stores/draft'
import type { VodEpisodeDraft, VodTitleDraft } from '@/types/contracts'

const props = defineProps<{ modelValue: boolean; title: VodTitleDraft | null }>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  preview: [episode: VodEpisodeDraft]
}>()
const store = useDraftStore()
const file = ref<File | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const progress = ref(0)
const error = ref('')
const form = reactive({ episodeNumber: 1, name: '正片', sortOrder: 0, enabled: true })
const currentTitle = computed(() => store.vodTitles.find((item) => item.id === props.title?.id) ?? props.title)

function bytes(value: number): string {
  if (value < 1024 * 1024) return `${Math.round(value / 1024)} KB`
  return `${(value / 1024 / 1024).toFixed(1)} MB`
}

function duration(value: number): string {
  const seconds = Math.round(value / 1000)
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
}

function choose(event: Event): void {
  const selected = (event.target as HTMLInputElement).files?.[0] ?? null
  if (!selected) return
  if (!selected.name.toLowerCase().endsWith('.mp4')) {
    error.value = '仅支持 MP4 文件'
    return
  }
  if (selected.size > 4 * 1024 * 1024 * 1024) {
    error.value = '视频文件不能超过 4 GB'
    return
  }
  file.value = selected
  error.value = ''
}

async function upload(): Promise<void> {
  if (!currentTitle.value || !file.value || uploading.value) {
    if (!file.value) error.value = '请选择 MP4 视频文件'
    return
  }
  if (!form.name.trim()) {
    error.value = '请输入分集名称'
    return
  }
  uploading.value = true
  progress.value = 0
  try {
    await store.uploadVodEpisode(
      currentTitle.value.id,
      file.value,
      { ...form, name: form.name.trim() },
      (value) => { progress.value = value },
    )
    file.value = null
    if (fileInput.value) fileInput.value.value = ''
    form.episodeNumber += 1
    form.name = `第${form.episodeNumber}集`
    progress.value = 100
  } catch (reason) {
    error.value = errorMessage(reason)
  } finally {
    uploading.value = false
  }
}

async function toggle(episode: VodEpisodeDraft): Promise<void> {
  await store.saveVodEpisode(episode.id, { enabled: !episode.enabled })
}

async function remove(episode: VodEpisodeDraft): Promise<void> {
  let confirmed = false
  try {
    await ElMessageBox.confirm(`确认删除“${episode.name}”及其本地视频文件？`, '删除分集', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
    confirmed = true
    await store.deleteVodEpisode(episode.id)
  } catch (reason) {
    if (confirmed) ElMessage.error(errorMessage(reason))
  }
}

function errorMessage(reason: unknown): string {
  const value = reason as { response?: { data?: { detail?: unknown } }; message?: string }
  return typeof value.response?.data?.detail === 'string'
    ? value.response.data.detail
    : value.message ?? '操作失败，请重试'
}
</script>

<template>
  <el-drawer
    :model-value="modelValue"
    :title="currentTitle ? `${currentTitle.title} · 分集管理` : '分集管理'"
    size="720px"
    :teleported="false"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <section class="vod-upload-panel">
      <div class="compact-grid">
        <label class="field-row"><span>集数</span><el-input-number v-model="form.episodeNumber" :min="1" /></label>
        <label class="field-row"><span>分集名称</span><el-input v-model="form.name" /></label>
      </div>
      <div class="vod-file-row">
        <label class="small-upload">
          选择 MP4
          <input ref="fileInput" type="file" accept="video/mp4,.mp4" :disabled="uploading" @change="choose">
        </label>
        <span>{{ file?.name ?? '单个文件，最大 4 GB' }}</span>
        <el-button type="primary" :loading="uploading" :disabled="!file" data-testid="upload-vod-episode" @click="upload">上传分集</el-button>
      </div>
      <el-progress v-if="uploading || progress" :percentage="progress" />
      <p v-if="error" class="field-error">{{ error }}</p>
    </section>

    <div class="vod-episode-list">
      <div v-for="episode in currentTitle?.episodes ?? []" :key="episode.id" class="vod-episode-row">
        <span><strong>{{ episode.episodeNumber }}. {{ episode.name }}</strong><small>{{ duration(episode.durationMs) }} · {{ episode.width }}×{{ episode.height }} · H.264/AAC · {{ bytes(episode.sizeBytes) }}</small></span>
        <button type="button" class="state-toggle" :class="{ active: episode.enabled }" @click="toggle(episode)">{{ episode.enabled ? '已启用' : '已停用' }}</button>
        <span class="row-actions">
          <button type="button" class="icon-command" title="预览分集" @click="emit('preview', episode)"><el-icon><VideoPlay /></el-icon></button>
          <button type="button" class="icon-command danger-command" title="删除分集" @click="remove(episode)"><el-icon><Delete /></el-icon></button>
        </span>
      </div>
      <div v-if="(currentTitle?.episodes.length ?? 0) === 0" class="empty-row">暂无分集</div>
    </div>
  </el-drawer>
</template>
