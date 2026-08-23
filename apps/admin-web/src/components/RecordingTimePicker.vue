<script setup lang="ts">
import { computed, ref, watch } from 'vue'

import type { RecordingTimeRange } from '@/types/contracts'

const props = defineProps<{
  modelValue: string | null
  ranges: RecordingTimeRange[]
  disabled?: boolean
}>()

const emit = defineEmits<{ 'update:modelValue': [value: string | null] }>()
const formatter = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', hourCycle: 'h23', minute: '2-digit',
})
const date = ref('')
const hour = ref('')
const minute = ref('')

function parts(value: string): Record<string, string> {
  return Object.fromEntries(formatter.formatToParts(new Date(value))
    .filter((part) => part.type !== 'literal')
    .map((part) => [part.type, part.value]))
}

function dateKey(value: string): string {
  const valueParts = parts(value)
  return `${valueParts.year}-${valueParts.month}-${valueParts.day}`
}

function utcForLocal(valueDate: string, valueHour: string, valueMinute: string): string {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(valueDate) || !/^\d{2}$/.test(valueHour) || !/^\d{2}$/.test(valueMinute)) return ''
  const [year, month, day] = valueDate.split('-').map(Number)
  const localUtc = Date.UTC(year!, month! - 1, day!, Number(valueHour), Number(valueMinute))
  return new Date(localUtc - 8 * 60 * 60 * 1000).toISOString().replace('.000Z', 'Z')
}

const dates = computed(() => {
  const values = new Set<string>()
  for (const range of props.ranges) {
    const start = dateKey(range.start)
    const end = dateKey(new Date(new Date(range.end).getTime() - 1).toISOString())
    for (let cursor = new Date(`${start}T00:00:00Z`); cursor <= new Date(`${end}T00:00:00Z`); cursor.setUTCDate(cursor.getUTCDate() + 1)) {
      values.add(cursor.toISOString().slice(0, 10))
    }
  }
  return [...values].sort()
})

function playable(value: string): boolean {
  const instant = new Date(value).getTime()
  if (Number.isNaN(instant)) return false
  return props.ranges.some((range) => instant >= new Date(range.start).getTime() && instant < new Date(range.end).getTime())
}

function hourAvailable(value: string): boolean {
  if (!date.value) return false
  return Array.from({ length: 60 }, (_, index) => index).some((item) => playable(utcForLocal(date.value, value, String(item).padStart(2, '0'))))
}

function firstMinute(): string {
  return Array.from({ length: 60 }, (_, index) => String(index).padStart(2, '0'))
    .find((value) => playable(utcForLocal(date.value, hour.value, value))) ?? ''
}

function resetFromRanges(): void {
  if (!props.ranges.length) {
    date.value = ''
    hour.value = ''
    minute.value = ''
    emit('update:modelValue', null)
    return
  }
  const initial = props.modelValue && playable(props.modelValue) ? parts(props.modelValue) : parts(props.ranges[0]!.start)
  date.value = `${initial.year}-${initial.month}-${initial.day}`
  hour.value = initial.hour
  minute.value = initial.minute
  if (!playable(utcForLocal(date.value, hour.value, minute.value))) minute.value = firstMinute()
}

watch(() => [props.modelValue, props.ranges] as const, resetFromRanges, { immediate: true, deep: true })
watch(date, () => {
  if (!hourAvailable(hour.value)) hour.value = Array.from({ length: 24 }, (_, index) => String(index).padStart(2, '0')).find(hourAvailable) ?? ''
  minute.value = firstMinute()
})
watch(hour, () => { minute.value = firstMinute() })
watch([date, hour, minute], () => {
  if (!date.value || !hour.value || !minute.value) return
  const value = utcForLocal(date.value, hour.value, minute.value)
  if (playable(value)) emit('update:modelValue', value)
})
</script>

<template>
  <div class="recording-time-picker" aria-label="录像时间">
    <select v-model="date" data-testid="recording-date" aria-label="录像日期" :disabled="disabled || dates.length === 0">
      <option v-for="item in dates" :key="item" :value="item">{{ item }}</option>
    </select>
    <select v-model="hour" data-testid="recording-hour" aria-label="录像小时" :disabled="disabled || !date">
      <option v-for="item in 24" :key="item" :value="String(item - 1).padStart(2, '0')" :disabled="!hourAvailable(String(item - 1).padStart(2, '0'))">{{ String(item - 1).padStart(2, '0') }}</option>
    </select>
    <select v-model="minute" data-testid="recording-minute" aria-label="录像分钟" :disabled="disabled || !hour">
      <option v-for="item in 60" :key="item" :value="String(item - 1).padStart(2, '0')" :disabled="!playable(utcForLocal(date, hour, String(item - 1).padStart(2, '0')))">{{ String(item - 1).padStart(2, '0') }}</option>
    </select>
  </div>
</template>
