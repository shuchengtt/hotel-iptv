<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  ArrowDown,
  ArrowUp,
  CircleCheck,
  Delete,
  Edit,
  Monitor,
  Refresh,
  Search,
  Upload,
  VideoCamera,
  VideoPlay,
  WarningFilled,
} from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { adminApi } from '@/api/admin'
import ChannelPreviewDialog from '@/components/ChannelPreviewDialog.vue'
import PageHeader from '@/components/PageHeader.vue'
import StreamStateBadge from '@/components/StreamStateBadge.vue'
import { useDraftStore } from '@/stores/draft'
import type { ChannelDraft, ChannelPatch, ProbeResult, RuntimeStream, SourceType } from '@/types/contracts'

const draftStore = useDraftStore()
const runtimeStreams = ref<RuntimeStream[]>([])
const previewOpen = ref(false)
const previewChannel = ref<Pick<ChannelDraft, 'number' | 'name'> | null>(null)
const previewStream = ref<RuntimeStream | null>(null)
const drawerOpen = ref(false)
const saving = ref(false)
const probing = ref(false)
const uploading = ref(false)
const activeOriginal = ref<ChannelDraft | null>(null)
const probeResult = ref<ProbeResult | null>(null)
const message = ref('')
const searchTerm = ref('')
const stateFilter = ref<'all' | 'enabled' | 'disabled'>('all')
const sourceFilter = ref<'all' | 'unicast' | 'multicast'>('all')
const form = reactive<ChannelDraft>({
  id: '', number: 1, name: '', slug: '', logoAssetId: null, sortOrder: 0,
  enabled: false, sourceType: 'rtsp', sourceUrl: '', sourceUsername: null,
  sourcePassword: null, sourceHeaders: {}, sourceMode: 'unicast',
  multicastAddress: '', multicastPort: null, mediaPath: '',
})

function clone<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T
}

const sortedChannels = computed(() => [...draftStore.channels].sort(
  (left, right) => left.sortOrder - right.sortOrder || left.number - right.number,
))
const enabledCount = computed(() => draftStore.channels.filter((channel) => channel.enabled).length)
const healthyCount = computed(() => runtimeStreams.value.filter(
  (stream) => stream.state === 'running' && stream.pathReady,
).length)
const reconnectingCount = computed(() => runtimeStreams.value.filter(
  (stream) => stream.state === 'reconnecting' || stream.state === 'starting',
).length)
const viewerCount = computed(() => runtimeStreams.value.reduce((total, stream) => total + stream.readers, 0))
const filteredChannels = computed(() => {
  const keyword = searchTerm.value.trim().toLocaleLowerCase('zh-CN')
  return sortedChannels.value.filter((channel) => {
    const matchesKeyword = !keyword
      || channel.name.toLocaleLowerCase('zh-CN').includes(keyword)
      || String(channel.number).includes(keyword)
      || channel.mediaPath.toLocaleLowerCase('zh-CN').includes(keyword)
    const matchesState = stateFilter.value === 'all'
      || (stateFilter.value === 'enabled' ? channel.enabled : !channel.enabled)
    const matchesSource = sourceFilter.value === 'all' || channel.sourceMode === sourceFilter.value
    return matchesKeyword && matchesState && matchesSource
  })
})

function runtime(channelId: string): RuntimeStream | undefined {
  return runtimeStreams.value.find((item) => item.channelId === channelId)
}

function sortedIndex(channelId: string): number {
  return sortedChannels.value.findIndex((item) => item.id === channelId)
}

function processingProfileLabel(value: RuntimeStream['processingProfile'] | ProbeResult['processingProfile']): string {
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
    .join('/')
  return [dimensions, codecs || '编码待检测', processingProfileLabel(stream.processingProfile)].join(' · ')
}

function logoUrl(channel: ChannelDraft): string | null {
  if (!channel.logoAssetId) return null
  return draftStore.assets.find((item) => item.id === channel.logoAssetId)?.contentUrl ?? null
}

function edit(channel: ChannelDraft): void {
  activeOriginal.value = clone(channel)
  Object.assign(form, clone(channel))
  probeResult.value = null
  message.value = ''
  drawerOpen.value = true
}

function preview(channel: ChannelDraft): void {
  previewChannel.value = { number: channel.number, name: channel.name }
  previewStream.value = runtime(channel.id) ?? null
  previewOpen.value = true
}

async function remove(channel: ChannelDraft): Promise<void> {
  let confirmed = false
  try {
    await ElMessageBox.confirm(
      `确认删除频道“${channel.name}”？删除后将进入待发布草稿。`,
      '删除频道',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
    confirmed = true
    await draftStore.deleteChannel(channel.id)
  } catch (error) {
    if (confirmed) ElMessage.error(safeErrorMessage(error))
  }
}

function validate(): string {
  if (!form.name.trim()) return '请输入频道名称'
  if (!form.slug.trim()) return '请输入频道标识'
  if (draftStore.channels.some((item) => item.id !== form.id && item.number === form.number)) {
    return '频道号不能重复'
  }
  if (form.sourceMode === 'multicast') {
    if (!isMulticastAddress(form.multicastAddress)) {
      return '请输入有效的 IPv4 组播地址'
    }
    if (
      form.multicastPort === null
      || !Number.isInteger(form.multicastPort)
      || form.multicastPort < 1
      || form.multicastPort > 65535
    ) {
      return '请输入 1 至 65535 的组播端口'
    }
  } else if (form.sourceUrl && !sourceMatches(form.sourceType, form.sourceUrl)) {
    return '信号源地址与所选类型不匹配'
  }
  return ''
}

function isMulticastAddress(value: string): boolean {
  const octets = value.trim().split('.')
  if (octets.length !== 4 || octets.some((octet) => !/^\d{1,3}$/.test(octet))) {
    return false
  }
  const numbers = octets.map(Number)
  return numbers[0]! >= 224
    && numbers[0]! <= 239
    && numbers.every((octet) => octet >= 0 && octet <= 255)
}

function sourceMatches(type: SourceType, value: string): boolean {
  if (value.includes('********')) return true
  if (type === 'rtsp') return /^rtsp:\/\//i.test(value)
  if (type === 'hls') return /^https?:\/\/.*\.m3u8(?:[?#].*)?$/i.test(value)
  return /^https?:\/\//i.test(value)
}

function changedPatch(original: ChannelDraft, current: ChannelDraft): ChannelPatch {
  const patch: ChannelPatch = {}
  const fields: (keyof ChannelPatch)[] = [
    'number', 'name', 'slug', 'logoAssetId', 'sortOrder', 'enabled', 'sourceType',
    'sourceUrl', 'sourceUsername', 'sourcePassword', 'sourceHeaders', 'sourceMode',
    'multicastAddress', 'multicastPort',
  ]
  for (const field of fields) {
    if (JSON.stringify(original[field]) !== JSON.stringify(current[field])) {
      Object.assign(patch, { [field]: clone(current[field]) })
    }
  }
  return patch
}

async function save(): Promise<void> {
  const validation = validate()
  message.value = validation
  if (validation || !activeOriginal.value) return
  const patch = changedPatch(activeOriginal.value, form)
  if (Object.keys(patch).length === 0) {
    drawerOpen.value = false
    return
  }
  saving.value = true
  try {
    await draftStore.saveChannel(form.id, patch)
    drawerOpen.value = false
  } catch (error) {
    message.value = safeErrorMessage(error)
  } finally {
    saving.value = false
  }
}

async function probe(): Promise<void> {
  probing.value = true
  probeResult.value = null
  message.value = ''
  try {
    probeResult.value = await adminApi.probeChannel(form.id)
  } catch (error) {
    message.value = safeErrorMessage(error)
  } finally {
    probing.value = false
  }
}

function safeErrorMessage(error: unknown): string {
  const candidate = error as { response?: { data?: { detail?: unknown } }; message?: string }
  const detail = candidate.response?.data?.detail
  const raw = typeof detail === 'string'
    ? detail
    : typeof candidate.message === 'string' ? candidate.message : '操作失败，请检查配置后重试'
  return raw
    .replace(/([a-z][a-z0-9+.-]*:\/\/)[^\s/@]+@/gi, '$1********@')
    .replace(/([?&][^=\s&]+)=([^&\s]+)/g, '$1=********')
}

async function toggle(channel: ChannelDraft): Promise<void> {
  await draftStore.saveChannel(channel.id, { enabled: !channel.enabled })
}

async function move(channel: ChannelDraft, direction: -1 | 1): Promise<void> {
  const index = sortedChannels.value.findIndex((item) => item.id === channel.id)
  const target = sortedChannels.value[index + direction]
  if (!target) return
  const sourceOrder = channel.sortOrder
  await Promise.all([
    draftStore.saveChannel(channel.id, { sortOrder: target.sortOrder }),
    draftStore.saveChannel(target.id, { sortOrder: sourceOrder }),
  ])
}

async function uploadLogo(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) {
    message.value = '仅支持 JPG、PNG 或 WebP 图片'
    return
  }
  if (file.size > 5 * 1024 * 1024) {
    message.value = '图片不能超过 5 MB'
    return
  }
  uploading.value = true
  try {
    const asset = await adminApi.uploadAsset(file)
    draftStore.assets.push(asset)
    form.logoAssetId = asset.id
  } finally {
    uploading.value = false
  }
}

async function refreshRuntimeStreams(): Promise<void> {
  try {
    runtimeStreams.value = await adminApi.listRuntimeStreams()
  } catch {
    runtimeStreams.value = []
  }
}

watch(() => draftStore.publishedRevision, () => void refreshRuntimeStreams())

onMounted(async () => {
  if (!draftStore.loaded) await draftStore.loadDraft()
  await refreshRuntimeStreams()
})
</script>

<template>
  <div class="channels-page">
    <PageHeader title="频道管理" description="维护本酒店电视转播流与信号源策略。" />

    <section class="channel-health-summary" data-testid="channel-health-summary" aria-label="频道服务健康摘要">
      <div class="health-metric">
        <span class="health-icon health-icon-channel"><el-icon><VideoCamera /></el-icon></span>
        <span><small>已启用频道</small><strong>{{ enabledCount }} / {{ draftStore.channels.length }}</strong><em>停用 {{ draftStore.channels.length - enabledCount }}</em></span>
      </div>
      <div class="health-metric">
        <span class="health-icon health-icon-success"><el-icon><CircleCheck /></el-icon></span>
        <span><small>正常运行</small><strong>{{ healthyCount }}</strong><em>本地流音视频就绪</em></span>
      </div>
      <div class="health-metric">
        <span class="health-icon health-icon-warning"><el-icon><Refresh /></el-icon></span>
        <span><small>重连中</small><strong>{{ reconnectingCount }}</strong><em>{{ reconnectingCount ? '正在尝试恢复' : '当前无重连任务' }}</em></span>
      </div>
      <div class="health-metric">
        <span class="health-icon health-icon-terminal"><el-icon><Monitor /></el-icon></span>
        <span><small>观看会话</small><strong>{{ viewerCount }}</strong><em>来自已发布本地流</em></span>
      </div>
    </section>

    <section class="channel-workspace">
      <div class="channel-toolbar" aria-label="频道筛选">
        <el-input v-model="searchTerm" clearable placeholder="搜索频道名称、频道号或本地路径" data-testid="channel-search">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="stateFilter" aria-label="启用状态">
          <el-option label="全部状态" value="all" />
          <el-option label="已启用" value="enabled" />
          <el-option label="已停用" value="disabled" />
        </el-select>
        <el-select v-model="sourceFilter" aria-label="接入方式">
          <el-option label="全部接入方式" value="all" />
          <el-option label="单播" value="unicast" />
          <el-option label="组播" value="multicast" />
        </el-select>
        <el-button title="刷新运行状态" @click="refreshRuntimeStreams"><el-icon><Refresh /></el-icon>刷新</el-button>
      </div>

    <section class="data-panel" v-loading="draftStore.loading">
      <div class="channel-table" role="table" aria-label="频道列表">
        <div class="channel-table-head" role="row">
          <span>排序</span><span>频道号</span><span>频道</span><span>接入方式 / 协议</span>
          <span>状态</span><span>观看会话</span><span>启用</span><span>操作</span>
        </div>
        <div
          v-for="channel in filteredChannels"
          :key="channel.id"
          class="channel-table-row"
          role="row"
          :data-testid="`channel-row-${channel.id}`"
        >
          <span class="reorder-actions">
            <button
              type="button"
              class="icon-command"
              :disabled="sortedIndex(channel.id) === 0 || filteredChannels.length !== sortedChannels.length"
              :data-testid="`move-up-${channel.id}`"
              title="上移频道"
              @click="move(channel, -1)"
            ><el-icon><ArrowUp /></el-icon></button>
            <button
              type="button"
              class="icon-command"
              :disabled="sortedIndex(channel.id) === sortedChannels.length - 1 || filteredChannels.length !== sortedChannels.length"
              :data-testid="`move-down-${channel.id}`"
              title="下移频道"
              @click="move(channel, 1)"
            ><el-icon><ArrowDown /></el-icon></button>
          </span>
          <strong>{{ channel.number }}</strong>
          <span class="channel-name-cell">
            <img v-if="logoUrl(channel)" :src="logoUrl(channel)!" :alt="`${channel.name} 台标`" />
            <span>
              {{ channel.name }}<small>{{ channel.mediaPath }}</small>
              <small v-if="runtime(channel.id)" class="quality-line">{{ qualitySummary(runtime(channel.id)!) }}</small>
              <small v-if="(runtime(channel.id)?.gopSeconds ?? 0) > 2" class="quality-warning" title="关键帧间隔偏长，会增加切台首帧等待时间"><el-icon><WarningFilled /></el-icon>切台可能超过 2 秒</small>
              <small v-if="Math.abs(runtime(channel.id)?.avOffsetMs ?? 0) > 100" class="quality-warning" title="音画起始时间偏差超过 100 毫秒"><el-icon><WarningFilled /></el-icon>音画同步偏差 {{ Math.abs(runtime(channel.id)?.avOffsetMs ?? 0) }} ms</small>
            </span>
          </span>
          <span class="source-mode-label">
            {{ channel.sourceMode === 'multicast' ? '组播 · UDP' : `单播 · ${channel.sourceType === 'http_stream' ? 'HTTP' : channel.sourceType.toUpperCase()}` }}
          </span>
          <StreamStateBadge :state="runtime(channel.id)?.state ?? 'disabled'" :ready="runtime(channel.id)?.pathReady" />
          <span>{{ runtime(channel.id)?.readers ?? 0 }}</span>
          <button
            type="button"
            class="state-toggle"
            :class="{ active: channel.enabled }"
            :aria-pressed="channel.enabled"
            :data-testid="`toggle-${channel.id}`"
            @click="toggle(channel)"
          >{{ channel.enabled ? '已启用' : '已停用' }}</button>
          <span class="row-actions">
            <button
              type="button"
              class="icon-command"
              :data-testid="`preview-${channel.id}`"
              title="预览已发布频道"
              @click="preview(channel)"
            ><el-icon><VideoPlay /></el-icon></button>
            <button
              type="button"
              class="icon-command edit-command"
              :data-testid="`edit-${channel.id}`"
              title="编辑频道"
              @click="edit(channel)"
            ><el-icon><Edit /></el-icon></button>
            <button
              type="button"
              class="icon-command danger-command"
              :data-testid="`delete-${channel.id}`"
              title="删除频道"
              @click="remove(channel)"
            ><el-icon><Delete /></el-icon></button>
          </span>
        </div>
        <div v-if="filteredChannels.length === 0" class="empty-row">暂无符合条件的频道</div>
      </div>
    </section>
    </section>

    <ChannelPreviewDialog
      v-model="previewOpen"
      :channel="previewChannel"
      :stream="previewStream"
    />

    <el-drawer v-model="drawerOpen" title="编辑频道草稿" size="520px" :teleported="false">
      <div class="channel-editor">
        <div v-if="message" class="form-notice error-notice channel-message" role="alert">{{ message }}</div>
        <div class="compact-grid">
          <label class="field-row"><span>频道号</span><el-input-number v-model="form.number" :min="1" :max="999" controls-position="right" data-testid="channel-number" /></label>
          <label class="field-row"><span>频道名称</span><el-input v-model="form.name" maxlength="255" data-testid="channel-name" /></label>
          <label class="field-row"><span>频道标识</span><el-input v-model="form.slug" maxlength="128" /></label>
          <div class="field-row"><span>接入方式</span>
            <div class="source-mode-switch" role="group" aria-label="频道接入方式">
              <button
                type="button"
                :class="{ active: form.sourceMode === 'unicast' }"
                :aria-pressed="form.sourceMode === 'unicast'"
                data-testid="source-mode-unicast"
                @click="form.sourceMode = 'unicast'"
              >单播</button>
              <button
                type="button"
                :class="{ active: form.sourceMode === 'multicast' }"
                :aria-pressed="form.sourceMode === 'multicast'"
                data-testid="source-mode-multicast"
                @click="form.sourceMode = 'multicast'"
              >组播</button>
            </div>
          </div>
          <label v-if="form.sourceMode === 'unicast'" class="field-row"><span>信号源类型</span>
            <el-select v-model="form.sourceType"><el-option label="RTSP" value="rtsp" /><el-option label="HLS" value="hls" /><el-option label="HTTP 连续流" value="http_stream" /></el-select>
          </label>
          <label v-if="form.sourceMode === 'unicast'" class="field-row field-wide"><span>信号源地址</span><el-input v-model="form.sourceUrl" data-testid="channel-source-url" placeholder="输入完整的新地址可替换现有信号源" /></label>
          <label v-if="form.sourceMode === 'unicast'" class="field-row"><span>源用户名</span><el-input v-model="form.sourceUsername" /></label>
          <label v-if="form.sourceMode === 'unicast'" class="field-row"><span>源密码</span><el-input v-model="form.sourcePassword" type="password" show-password /></label>
          <label v-if="form.sourceMode === 'multicast'" class="field-row field-wide"><span>IPv4 组播地址</span><el-input v-model="form.multicastAddress" data-testid="multicast-address" placeholder="例如 239.3.1.129" /></label>
          <label v-if="form.sourceMode === 'multicast'" class="field-row"><span>组播端口</span><el-input-number v-model="form.multicastPort" :min="1" :max="65535" controls-position="right" data-testid="multicast-port" /></label>
        </div>

        <div class="channel-logo-editor">
          <span>频道台标</span>
          <img v-if="logoUrl(form)" :src="logoUrl(form)!" alt="频道台标" />
          <label class="small-upload" title="上传频道台标">
            <el-icon><Upload /></el-icon><span>{{ uploading ? '上传中' : '上传台标' }}</span>
            <input type="file" accept="image/jpeg,image/png,image/webp" :disabled="uploading" @change="uploadLogo" />
          </label>
        </div>

        <div v-if="probeResult" class="probe-result" role="status">
          <strong>{{ probeResult.compatible ? '信号源兼容' : '信号源不兼容' }}</strong>
          <span>{{ probeResult.videoCodec ?? '-' }} / {{ probeResult.audioCodec ?? '-' }}</span>
          <span>{{ probeResult.width ?? '-' }} × {{ probeResult.height ?? '-' }}</span>
          <span>{{ probeResult.bitrateBps ? `${(probeResult.bitrateBps / 1_000_000).toFixed(1)} Mbps` : '-' }}</span>
          <span>{{ processingProfileLabel(probeResult.processingProfile) }}</span>
          <span>{{ probeResult.frameRate ? `${probeResult.frameRate.toFixed(2)} fps` : '-' }}</span>
          <span>{{ probeResult.gopSeconds === null ? 'GOP -' : `GOP ${probeResult.gopSeconds.toFixed(1)} 秒` }}</span>
          <span>{{ probeResult.avOffsetMs === null ? '音画偏移 -' : `音画偏移 ${probeResult.avOffsetMs} ms` }}</span>
        </div>
      </div>
      <template #footer>
        <div class="drawer-actions">
          <el-button :loading="probing" data-testid="probe-channel" @click="probe">检测信号源</el-button>
          <el-button @click="drawerOpen = false">取消</el-button>
          <el-button type="primary" :loading="saving" data-testid="save-channel" @click="save">保存草稿</el-button>
        </div>
      </template>
    </el-drawer>
  </div>
</template>
