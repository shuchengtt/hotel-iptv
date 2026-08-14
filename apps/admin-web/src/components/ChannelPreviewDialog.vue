<script setup lang="ts">
import Hls, { type ErrorData } from 'hls.js'
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'

import type { RuntimeStream } from '@/types/contracts'

type PreviewChannel = { number: number; name: string }
type PreviewState = 'idle' | 'loading' | 'playing' | 'offline' | 'unsupported' | 'error'

const props = defineProps<{
  modelValue: boolean
  channel: PreviewChannel | null
  stream: RuntimeStream | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()

const video = ref<HTMLVideoElement | null>(null)
const state = ref<PreviewState>('idle')
let player: Hls | null = null
let requestGeneration = 0

const open = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const title = computed(() => props.channel
  ? `频道预览 · ${props.channel.number} ${props.channel.name}`
  : '频道预览')

const statusMessage = computed(() => ({
  idle: '',
  loading: '正在加载当前已发布频道…',
  playing: '',
  offline: '当前已发布频道未在线',
  unsupported: '当前浏览器不支持频道预览',
  error: '频道预览失败，请检查本地流状态',
})[state.value])

function previewUrl(mediaPath: string): string {
  const normalized = mediaPath.startsWith('/') ? mediaPath : `/${mediaPath}`
  return `/preview-hls${normalized}/index.m3u8`
}

function clearVideo(): void {
  const element = video.value
  if (!element) return
  element.pause()
  element.removeAttribute('src')
  element.load()
}

function teardown(): void {
  requestGeneration += 1
  player?.destroy()
  player = null
  clearVideo()
  state.value = 'idle'
}

async function startPreview(): Promise<void> {
  teardown()
  if (!props.modelValue) return
  if (!props.stream?.pathReady) {
    state.value = 'offline'
    return
  }

  const generation = requestGeneration
  state.value = 'loading'
  for (let attempt = 0; attempt < 3 && !video.value; attempt += 1) {
    await nextTick()
  }
  if (generation !== requestGeneration || !props.modelValue) return

  const element = video.value
  if (!element) {
    state.value = 'error'
    return
  }

  const source = previewUrl(props.stream.mediaPath)
  if (Hls.isSupported()) {
    const instance = new Hls()
    player = instance
    instance.on(Hls.Events.MANIFEST_PARSED, () => {
      if (player !== instance) return
      state.value = 'playing'
      void element.play().catch(() => undefined)
    })
    instance.on(Hls.Events.ERROR, (_event: string, data: ErrorData) => {
      if (!data.fatal || player !== instance) return
      state.value = 'error'
      instance.destroy()
      player = null
    })
    instance.loadSource(source)
    instance.attachMedia(element)
    return
  }

  if (element.canPlayType('application/vnd.apple.mpegurl')) {
    element.src = source
    void element.play().catch(() => undefined)
    return
  }

  state.value = 'unsupported'
}

watch(
  [() => props.modelValue, () => props.stream],
  () => void startPreview(),
  { immediate: true },
)

onBeforeUnmount(teardown)
</script>

<template>
  <el-dialog
    v-model="open"
    class="channel-preview-dialog"
    :title="title"
    width="min(760px, calc(100vw - 32px))"
    align-center
    :close-on-click-modal="false"
    :teleported="false"
    @closed="teardown"
  >
    <div class="channel-preview-surface">
      <video
        ref="video"
        class="channel-preview-video"
        controls
        autoplay
        playsinline
        data-testid="channel-preview-video"
        @playing="state = 'playing'"
        @error="state = 'error'"
      />
      <div
        v-if="statusMessage"
        class="channel-preview-status"
        :class="`channel-preview-status-${state}`"
        role="status"
        aria-live="polite"
      >
        {{ statusMessage }}
      </div>
    </div>
  </el-dialog>
</template>
