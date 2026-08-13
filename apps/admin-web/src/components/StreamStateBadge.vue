<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ state: string; ready?: boolean }>()

const view = computed(() => {
  if (props.state === 'running' && props.ready !== false) return { label: '运行中', tone: 'success' }
  if (props.state === 'reconnecting' || props.state === 'starting') return { label: '重连中', tone: 'warning' }
  if (props.state === 'error') return { label: '异常', tone: 'danger' }
  return { label: '未运行', tone: 'neutral' }
})
</script>

<template>
  <span class="stream-badge" :class="`stream-badge-${view.tone}`">
    <span class="stream-badge-dot" aria-hidden="true" />
    {{ view.label }}
  </span>
</template>
