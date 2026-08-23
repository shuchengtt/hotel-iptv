<script setup lang="ts">
import { computed, ref } from 'vue'
import { Delete, Refresh, VideoPlay, WarningFilled } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { adminApi } from '@/api/admin'
import RecordingPreviewDialog from '@/components/RecordingPreviewDialog.vue'
import RecordingTimePicker from '@/components/RecordingTimePicker.vue'
import { useVisiblePolling } from '@/composables/useVisiblePolling'
import type { RecordingChannelStatus, RecordingOverview } from '@/types/contracts'

const overview = ref<RecordingOverview | null>(null)
const channels = ref<RecordingChannelStatus[]>([])
const serviceError = ref<string | null>(null)
const loading = ref(false)
const cleaning = ref(false)
const selectedIds = ref<string[]>([])
const previewChannel = ref<RecordingChannelStatus | null>(null)
const previewStart = ref<string | null>(null)
const previewOpen = ref(false)
const selectedStarts = ref<Record<string, string | null>>({})
let refreshPromise: Promise<void> | null = null

function sortChannels(items: RecordingChannelStatus[]): RecordingChannelStatus[] {
  return [...items].sort((left, right) => left.number - right.number || left.name.localeCompare(right.name, 'zh-CN') || left.channelId.localeCompare(right.channelId))
}

function formatBytes(value: number | null): string {
  if (value === null) return '-'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const index = Math.min(Math.floor(Math.log(Math.max(value, 1)) / Math.log(1024)), units.length - 1)
  const amount = value / 1024 ** index
  return `${Number.isInteger(amount) ? amount : amount.toFixed(1)} ${units[index]}`
}

function formatDuration(seconds: number): string {
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  return hours ? `${hours} 小时 ${minutes} 分钟` : `${minutes} 分钟`
}

function statusText(state: RecordingOverview['state'] | undefined): string {
  return { normal: '录像正常', warning: '空间预警', paused: '录像已暂停', offline: '磁盘离线', error: '服务异常' }[state ?? 'error']
}

function rangeText(channel: RecordingChannelStatus): string {
  if (!channel.ranges.length) return '暂无可播放录像'
  return channel.gapCount ? `存在 ${channel.gapCount} 段不可播放区间` : '录像连续可播放'
}

function defaultStart(channel: RecordingChannelStatus): string | null {
  if (!channel.latest) return null
  return new Date(new Date(channel.latest).getTime() - 60_000).toISOString().replace('.000Z', 'Z')
}

const capacityPercentage = computed(() => {
  const current = overview.value
  if (!current || current.totalBytes === null || current.usedBytes === null || current.totalBytes === 0) return 0
  return Math.min(100, Math.round(current.usedBytes / current.totalBytes * 100))
})

const selectedChannels = computed(() => channels.value.filter((channel) => selectedIds.value.includes(channel.channelId)))
const cleanupCutoff = computed(() => selectedChannels.value.map((channel) => channel.latest).filter((value): value is string => value !== null).sort().at(-1) ?? null)

function refresh(): Promise<void> {
  if (refreshPromise) return refreshPromise
  loading.value = true
  refreshPromise = Promise.all([adminApi.getRecordingOverview(), adminApi.listRecordingChannels()])
    .then(([nextOverview, nextChannels]) => {
      overview.value = nextOverview
      channels.value = sortChannels(nextChannels.items)
      serviceError.value = nextOverview.serviceError ?? nextChannels.serviceError
      selectedStarts.value = Object.fromEntries(channels.value.map((channel) => [channel.channelId, selectedStarts.value[channel.channelId] ?? defaultStart(channel)]))
    })
    .finally(() => {
      loading.value = false
      refreshPromise = null
    })
  return refreshPromise
}

function preview(channel: RecordingChannelStatus): void {
  previewChannel.value = channel
  previewStart.value = selectedStarts.value[channel.channelId] ?? defaultStart(channel)
  previewOpen.value = true
}

function toggleChannel(channelId: string, checked: boolean): void {
  selectedIds.value = checked
    ? [...new Set([...selectedIds.value, channelId])]
    : selectedIds.value.filter((value) => value !== channelId)
}

async function cleanup(): Promise<void> {
  if (cleaning.value || !selectedChannels.value.length || !cleanupCutoff.value) return
  const channelIds = selectedChannels.value.map((channel) => channel.channelId)
  const names = selectedChannels.value.map((channel) => channel.name).join('、')
  const cutoff = cleanupCutoff.value
  cleaning.value = true
  try {
    try {
      await ElMessageBox.confirm(`确认清理频道“${names}”在 ${cutoff} 之前的录像？`, '清理录像', {
        type: 'warning', confirmButtonText: '确认清理', cancelButtonText: '取消',
      })
    } catch {
      return
    }
    let result
    try {
      result = await adminApi.cleanupRecordings({ channelIds, cutoff })
    } catch (error) {
      ElMessage.error(cleanupErrorMessage(error))
      return
    }
    ElMessage.success(`已回收 ${formatBytes(result.reclaimedBytes)}，删除 ${result.deletedCount} 个文件`)
    try {
      await refresh()
    } catch {
      ElMessage.warning('录像已清理，但状态刷新失败，请手动刷新确认。')
    }
  } finally {
    cleaning.value = false
  }
}

function cleanupErrorMessage(error: unknown): string {
  const detail = (error as { response?: { data?: { detail?: unknown } } }).response?.data?.detail
  const message = typeof detail === 'string'
    ? detail
    : detail && typeof detail === 'object' && 'message' in detail && typeof detail.message === 'string'
      ? detail.message
      : '请检查录像服务与存储状态后重试'
  return `清理录像失败：${message}`
}

useVisiblePolling(refresh)
</script>

<template>
  <div class="recordings-page">
    <header class="page-header">
      <div><h1>录像管理</h1><p>查看频道录像状态、可播放区间与存储容量。</p></div>
      <div class="page-header-actions"><el-tooltip content="刷新录像状态"><el-button circle data-testid="refresh-recordings" :loading="loading" @click="refresh"><el-icon><Refresh /></el-icon></el-button></el-tooltip></div>
    </header>

    <div class="recording-summary-band" :class="`recording-state-${overview?.state ?? 'error'}`" v-loading="loading">
      <div class="recording-summary-state"><el-icon><WarningFilled /></el-icon><span>录像状态</span><strong>{{ statusText(overview?.state) }}</strong><small>{{ overview?.recorder.lastError ?? overview?.alert ?? '状态自动刷新' }}</small></div>
      <div><span>存储容量</span><strong>{{ formatBytes(overview?.usedBytes ?? null) }} / {{ formatBytes(overview?.totalBytes ?? null) }}</strong><el-progress :percentage="capacityPercentage" :stroke-width="7" :show-text="false" /></div>
      <div><span>可写时长</span><strong>{{ overview?.estimatedWritableSeconds === null || overview?.estimatedWritableSeconds === undefined ? '-' : formatDuration(overview.estimatedWritableSeconds) }}</strong><small>暂停阈值 {{ formatBytes(overview?.pauseThresholdBytes ?? null) }}</small></div>
      <div><span>录像保留</span><strong>{{ overview?.retentionHours ?? 0 }} 小时</strong><small>{{ serviceError ?? '当前已发布频道录像' }}</small></div>
    </div>

    <section class="recording-table-section" v-loading="loading">
      <div class="panel-title"><h2>频道录像</h2><span>时间以中国标准时间显示，灰色分钟不可播放。</span><el-tooltip content="清理所选频道的历史录像"><el-button type="danger" plain data-testid="cleanup-recordings" :loading="cleaning" :disabled="cleaning || selectedChannels.length === 0 || !cleanupCutoff" @click="cleanup"><el-icon><Delete /></el-icon>清理所选</el-button></el-tooltip></div>
      <div class="recording-table-scroll">
        <table class="recording-table" aria-label="频道录像状态">
          <thead><tr><th scope="col">频道</th><th scope="col">录像状态</th><th scope="col">可播放时长</th><th scope="col">时间选择</th><th scope="col">操作</th></tr></thead>
          <tbody>
            <tr v-for="channel in channels" :key="channel.channelId" :data-testid="`recording-row-${channel.channelId}`">
              <td><div class="recording-channel-cell"><el-checkbox :model-value="selectedIds.includes(channel.channelId)" :data-testid="`select-recording-${channel.channelId}`" @change="toggleChannel(channel.channelId, Boolean($event))" /><span><strong>{{ channel.number }} · {{ channel.name }}</strong><small>{{ channel.lastWrite ? `最近写入 ${channel.lastWrite}` : '暂无最近写入记录' }}</small></span></div></td>
              <td><strong>{{ channel.recorderState === 'synced' ? '已同步' : '待同步' }}</strong><small :class="{ 'recording-gap': channel.gapCount > 0 }">{{ rangeText(channel) }}</small></td>
              <td>{{ channel.playableSeconds ? formatDuration(channel.playableSeconds) : '-' }}</td>
              <td><RecordingTimePicker v-model="selectedStarts[channel.channelId]" :ranges="channel.ranges" :disabled="channel.ranges.length === 0" /></td>
              <td><div class="recording-actions"><el-tooltip content="预览录像"><button type="button" class="icon-command" :data-testid="`preview-recording-${channel.channelId}`" :disabled="!selectedStarts[channel.channelId]" @click="preview(channel)"><el-icon><VideoPlay /></el-icon></button></el-tooltip></div></td>
            </tr>
            <tr v-if="channels.length === 0" class="empty-row"><td colspan="5">暂无已发布频道录像</td></tr>
          </tbody>
        </table>
      </div>
    </section>

    <RecordingPreviewDialog v-model="previewOpen" :channel="previewChannel" :start="previewStart" :storage-state="overview?.state ?? 'error'" />
  </div>
</template>
