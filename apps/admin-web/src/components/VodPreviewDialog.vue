<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'

import type { VodEpisodeDraft } from '@/types/contracts'

const props = defineProps<{
  modelValue: boolean
  title: string
  episode: VodEpisodeDraft | null
}>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
const video = ref<HTMLVideoElement | null>(null)

function release(): void {
  if (!video.value) return
  video.value.pause()
  video.value.removeAttribute('src')
  video.value.load()
}

watch(() => props.modelValue, async (open) => {
  if (!open) {
    release()
    return
  }
  await nextTick()
  if (video.value && props.episode) {
    video.value.src = props.episode.mediaUrl
    video.value.load()
  }
})
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="episode ? `${title} · ${episode.name}` : title"
    width="760px"
    class="vod-preview-dialog"
    :teleported="false"
    @update:model-value="emit('update:modelValue', $event)"
    @closed="release"
  >
    <div class="vod-preview-surface">
      <video
        ref="video"
        data-testid="vod-preview-video"
        class="vod-preview-video"
        controls
        preload="metadata"
        :src="modelValue ? episode?.mediaUrl : undefined"
      />
    </div>
  </el-dialog>
</template>
