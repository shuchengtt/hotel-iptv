<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'

import { adminApi } from '@/api/admin'
import type { RecordingChannelStatus, RecordingPreviewErrorCode } from '@/types/contracts'

const props = defineProps<{
  modelValue: boolean
  channel: RecordingChannelStatus | null
  start: string | null
  storageState: string
}>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
const video = ref<HTMLVideoElement | null>(null)
const sourceUrl = ref<string | null>(null)
const errorCode = ref<string | null>(null)
let generation = 0

const open = computed({ get: () => props.modelValue, set: (value: boolean) => emit('update:modelValue', value) })
const title = computed(() => props.channel ? `录像预览 · ${props.channel.number} ${props.channel.name}` : '录像预览')
const errorText = computed(() => ({
  DISK_OFFLINE: '录像磁盘离线',
  RECORDER_UNAVAILABLE: '录像服务暂不可用',
  NO_RECORDING: '该频道暂无录像',
  TIME_EXPIRED: '所选时间已过期',
  TIME_IN_FUTURE: '所选时间不能晚于当前时间',
  RECORDING_GAP: '所选时间段无录像',
  CHANNEL_NOT_AVAILABLE: '频道不在当前已发布配置中',
  INVALID_TIMESTAMP: '所选时间无效',
  MEDIA_LOAD_FAILED: '媒体加载失败，请稍后重试',
}[errorCode.value as RecordingPreviewErrorCode | 'DISK_OFFLINE' | 'MEDIA_LOAD_FAILED'] ?? '录像预览失败'))

function release(): void {
  sourceUrl.value = null
  if (!video.value) return
  video.value.pause()
  video.value.removeAttribute('src')
  video.value.load()
}

async function loadPreview(): Promise<void> {
  generation += 1
  const current = generation
  errorCode.value = null
  release()
  if (!props.modelValue || !props.channel || !props.start) return
  if (props.storageState === 'offline') {
    errorCode.value = 'DISK_OFFLINE'
    return
  }
  try {
    const manifest = await adminApi.getRecordingManifest(props.channel.channelId, props.start)
    if (current !== generation || !props.modelValue) return
    sourceUrl.value = manifest.blocks[0]?.url ?? null
    if (!sourceUrl.value) errorCode.value = 'NO_RECORDING'
    await nextTick()
    video.value?.load()
  } catch (error) {
    if (current !== generation) return
    const candidate = error as { code?: string; response?: { data?: { detail?: { code?: string } } } }
    errorCode.value = candidate.code ?? candidate.response?.data?.detail?.code ?? 'RECORDER_UNAVAILABLE'
  }
}

watch([() => props.modelValue, () => props.channel, () => props.start, () => props.storageState], () => void loadPreview(), { immediate: true })
</script>

<template>
  <el-dialog v-model="open" :title="title" class="recording-preview-dialog" width="min(760px, calc(100vw - 32px))" align-center :teleported="false" :close-on-click-modal="false" @closed="release">
    <div class="recording-preview-surface">
      <video ref="video" data-testid="recording-preview-video" class="recording-preview-video" controls preload="metadata" :src="sourceUrl ?? undefined" @error="errorCode = 'MEDIA_LOAD_FAILED'" />
      <div v-if="errorCode || (!sourceUrl && modelValue)" class="recording-preview-status" role="status" aria-live="polite">{{ errorCode ? errorText : '正在加载录像…' }}</div>
    </div>
  </el-dialog>
</template>
