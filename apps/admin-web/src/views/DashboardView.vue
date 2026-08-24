<script setup lang="ts">
import { computed, ref } from 'vue'
import { CopyDocument, Document, Refresh } from '@element-plus/icons-vue'

import { adminApi } from '@/api/admin'
import PageHeader from '@/components/PageHeader.vue'
import StreamStateBadge from '@/components/StreamStateBadge.vue'
import { useVisiblePolling } from '@/composables/useVisiblePolling'
import type { RuntimeLog, RuntimeStream, RuntimeSummary } from '@/types/contracts'
import { diagnosticText, redactDiagnostic } from '@/utils/diagnostics'

const summary = ref<RuntimeSummary | null>(null)
const streams = ref<RuntimeStream[]>([])
const logs = ref<RuntimeLog[]>([])
const loading = ref(false)
const logsOpen = ref(false)
const streamDetailOpen = ref(false)
const selectedStream = ref<RuntimeStream | null>(null)
const copied = ref(false)
let refreshPromise: Promise<void> | null = null

const bitrate = computed(() => summary.value
  ? `${(summary.value.aggregateBitrateBps / 1_000_000).toFixed(1)} Mbps`
  : '-')

function refresh(): Promise<void> {
  if (refreshPromise) return refreshPromise
  loading.value = true
  refreshPromise = Promise.all([adminApi.getRuntimeSummary(), adminApi.listRuntimeStreams()])
    .then(([nextSummary, nextStreams]) => {
      summary.value = nextSummary
      streams.value = nextStreams
    })
    .finally(() => {
      loading.value = false
      refreshPromise = null
    })
  return refreshPromise
}

async function loadLogs(): Promise<void> {
  const page = await adminApi.listRuntimeLogs({ limit: 100 })
  logs.value = page.items.map((item) => redactDiagnostic(item) as RuntimeLog)
  logsOpen.value = true
}

async function copyLogs(): Promise<void> {
  await navigator.clipboard.writeText(JSON.stringify(logs.value, null, 2))
  copied.value = true
}

function formatDate(value: string | null): string {
  if (!value) return '-'
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
  }).format(new Date(value))
}

function profileLabel(value: RuntimeStream['processingProfile']): string {
  if (value === 'audio_transcode') return '仅音频转 AAC'
  if (value === 'audio_resync') return '音频同步修正'
  if (value === 'copy') return '原码转封装'
  return '质量信息待检测'
}

function qualitySummary(stream: RuntimeStream): string {
  const dimensions = stream.width && stream.height ? `${stream.width} × ${stream.height}` : '分辨率待检测'
  const codecs = [stream.outputVideoCodec, stream.outputAudioCodec]
    .map((item) => item?.toUpperCase().replace('H264', 'H.264'))
    .filter(Boolean)
    .join('/') || '编码待检测'
  return `${dimensions} · ${codecs} · ${profileLabel(stream.processingProfile)}`
}

function openStreamDetail(stream: RuntimeStream): void {
  selectedStream.value = stream
  streamDetailOpen.value = true
}

useVisiblePolling(refresh)
</script>

<template>
  <div class="dashboard-page">
    <PageHeader title="运行概览" description="查看本地拉流、RTSP 会话与终端运行情况。">
      <template #actions>
        <el-button title="查看运行日志" @click="loadLogs"><el-icon><Document /></el-icon>运行日志</el-button>
        <el-button title="刷新运行状态" data-testid="refresh-dashboard" :loading="loading" @click="refresh"><el-icon><Refresh /></el-icon>刷新</el-button>
      </template>
    </PageHeader>

    <div class="metric-strip" v-loading="loading">
      <div><span>运行频道</span><strong>{{ summary?.channels.running ?? 0 }} / {{ summary?.channels.total ?? 0 }}</strong><small>重连 {{ summary?.channels.reconnecting ?? 0 }} · 异常 {{ summary?.channels.error ?? 0 }}</small></div>
      <div><span>RTSP 会话</span><strong>{{ summary?.rtspSessions.total ?? 0 }}</strong><small>观看 {{ summary?.rtspSessions.readers ?? 0 }} · 发布 {{ summary?.rtspSessions.publishers ?? 0 }}</small></div>
      <div><span>本地总码率</span><strong>{{ bitrate }}</strong><small>MediaMTX 就绪 {{ summary?.paths.ready ?? 0 }} / {{ summary?.paths.total ?? 0 }}</small></div>
      <div><span>在线终端</span><strong>{{ summary?.terminals.online ?? 0 }} / {{ summary?.terminals.total ?? 0 }}</strong><small>最近状态自动刷新</small></div>
    </div>

    <section class="data-panel dashboard-streams">
      <div class="panel-title"><h2>频道运行状态</h2><span>FFmpeg 常驻拉流与本地 RTSP 分发</span></div>
      <div class="runtime-table" role="table">
        <div class="runtime-table-head" role="row"><span>频道</span><span>状态</span><span>发布会话</span><span>观看会话</span><span>重试</span><span>最近启动</span><span>最后错误</span></div>
        <div v-for="stream in streams" :key="stream.channelId" class="runtime-table-row" role="row">
          <span><strong>{{ stream.number }} · {{ stream.name }}</strong><small>{{ stream.mediaPath }}</small><small>{{ qualitySummary(stream) }}</small></span>
          <StreamStateBadge :state="stream.state" :ready="stream.pathReady" />
          <span>{{ stream.publishers }}</span><span>{{ stream.readers }}</span>
          <span>{{ stream.retryCount ? `重试 ${stream.retryCount} 次` : '-' }}</span>
          <span>{{ formatDate(stream.lastStartedAt) }}</span>
          <span class="diagnostic-cell" :title="diagnosticText(stream.lastError)">
            <span>{{ diagnosticText(stream.lastError) || '-' }}</span>
            <button type="button" class="icon-command" :data-testid="`stream-detail-${stream.channelId}`" title="查看流详情" @click="openStreamDetail(stream)"><el-icon><Document /></el-icon></button>
          </span>
        </div>
        <div v-if="streams.length === 0" class="empty-row">暂无已发布频道</div>
      </div>
    </section>

    <el-drawer v-model="logsOpen" title="运行日志" size="620px" :teleported="false">
      <div class="log-toolbar">
        <el-button circle title="刷新日志" @click="loadLogs"><el-icon><Refresh /></el-icon></el-button>
        <el-button circle title="复制日志" @click="copyLogs"><el-icon><CopyDocument /></el-icon></el-button>
        <span v-if="copied">已复制</span>
      </div>
      <div class="log-list">
        <article v-for="item in logs" :key="item.id">
          <header><strong>{{ item.action }}</strong><time>{{ formatDate(item.createdAt) }}</time></header>
          <pre>{{ JSON.stringify(item.details, null, 2) }}</pre>
        </article>
        <div v-if="logs.length === 0" class="empty-row">暂无运行日志</div>
      </div>
    </el-drawer>

    <el-drawer v-model="streamDetailOpen" :title="selectedStream ? `${selectedStream.number} · ${selectedStream.name}` : '流详情'" size="560px" :teleported="false">
      <div v-if="selectedStream" class="stream-detail">
        <dl>
          <div><dt>输出质量</dt><dd>{{ qualitySummary(selectedStream) }}</dd></div>
          <div><dt>输入编码</dt><dd>{{ selectedStream.inputVideoCodec ?? '-' }} / {{ selectedStream.inputAudioCodec ?? '-' }}</dd></div>
          <div><dt>帧率 / 码率</dt><dd>{{ selectedStream.frameRate ?? '-' }} fps / {{ selectedStream.bitrateBps ? `${(selectedStream.bitrateBps / 1_000_000).toFixed(2)} Mbps` : '-' }}</dd></div>
          <div><dt>本地 HLS</dt><dd>{{ selectedStream.hlsReady ? '音视频就绪' : '未就绪' }}</dd></div>
          <div v-if="(selectedStream.gopSeconds ?? 0) > 2" class="quality-warning"><dt>切台告警</dt><dd>关键帧间隔 {{ selectedStream.gopSeconds }} 秒，切台可能超过 2 秒</dd></div>
          <div v-if="Math.abs(selectedStream.avOffsetMs ?? 0) > 100" class="quality-warning"><dt>同步告警</dt><dd>音画同步偏差 {{ Math.abs(selectedStream.avOffsetMs ?? 0) }} ms</dd></div>
        </dl>
        <h3>FFmpeg 最近日志</h3>
        <pre>{{ diagnosticText(selectedStream.recentLog) || '暂无日志' }}</pre>
      </div>
    </el-drawer>
  </div>
</template>
