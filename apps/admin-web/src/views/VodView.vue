<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Delete, Edit, Files, Plus, VideoPlay } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { adminApi } from '@/api/admin'
import PageHeader from '@/components/PageHeader.vue'
import VodEpisodeManager from '@/components/VodEpisodeManager.vue'
import VodPreviewDialog from '@/components/VodPreviewDialog.vue'
import VodTitleDialog from '@/components/VodTitleDialog.vue'
import { useDraftStore } from '@/stores/draft'
import type { VodCategory, VodEpisodeDraft, VodTitleCreate, VodTitleDraft } from '@/types/contracts'

const store = useDraftStore()
const search = ref('')
const category = ref<'all' | VodCategory>('all')
const state = ref<'all' | 'enabled' | 'disabled'>('all')
const storageBytes = ref(0)
const storageEpisodes = ref(0)
const titleDialogOpen = ref(false)
const episodeManagerOpen = ref(false)
const previewOpen = ref(false)
const editing = ref<VodTitleDraft | null>(null)
const activeTitle = ref<VodTitleDraft | null>(null)
const previewEpisode = ref<VodEpisodeDraft | null>(null)
const saving = ref(false)

const labels: Record<VodCategory, string> = {
  movie: '电影', tv_series: '电视剧', variety: '综艺', animation: '动漫', short_drama: '短剧',
}

const filtered = computed(() => store.vodTitles.filter((item) => {
  const query = search.value.trim().toLowerCase()
  return (!query || item.title.toLowerCase().includes(query) || item.introduction.toLowerCase().includes(query))
    && (category.value === 'all' || item.category === category.value)
    && (state.value === 'all' || item.enabled === (state.value === 'enabled'))
}).sort((left, right) => left.sortOrder - right.sortOrder))

function formatBytes(value: number): string {
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${Math.round(value / 1024)} KB`
  if (value < 1024 * 1024 * 1024) return `${(value / 1024 / 1024).toFixed(1)} MB`
  return `${(value / 1024 / 1024 / 1024).toFixed(2)} GB`
}

function duration(item: VodTitleDraft): string {
  const seconds = Math.round(item.episodes.reduce((sum, episode) => sum + episode.durationMs, 0) / 1000)
  return seconds < 60 ? `${seconds} 秒` : `${Math.floor(seconds / 60)} 分钟`
}

function cover(item: VodTitleDraft): string | null {
  return store.assets.find((asset) => asset.id === item.coverAssetId)?.contentUrl ?? null
}

function create(): void {
  editing.value = null
  titleDialogOpen.value = true
}

function edit(item: VodTitleDraft): void {
  editing.value = item
  titleDialogOpen.value = true
}

async function save(value: VodTitleCreate): Promise<void> {
  saving.value = true
  try {
    if (editing.value) await store.saveVodTitle(editing.value.id, value)
    else await store.createVodTitle(value)
    titleDialogOpen.value = false
  } catch (reason) {
    ElMessage.error(errorMessage(reason))
  } finally {
    saving.value = false
  }
}

function manage(item: VodTitleDraft): void {
  activeTitle.value = item
  episodeManagerOpen.value = true
}

function preview(item: VodTitleDraft, episode = item.episodes[0] ?? null): void {
  if (!episode) {
    ElMessage.warning('请先上传分集视频')
    return
  }
  activeTitle.value = item
  previewEpisode.value = episode
  previewOpen.value = true
}

async function toggle(item: VodTitleDraft): Promise<void> {
  try {
    await store.saveVodTitle(item.id, { enabled: !item.enabled })
  } catch (reason) {
    ElMessage.error(errorMessage(reason))
  }
}

async function remove(item: VodTitleDraft): Promise<void> {
  let confirmed = false
  try {
    await ElMessageBox.confirm(`确认删除节目“${item.title}”及其全部本地视频？`, '删除点播节目', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
    confirmed = true
    await store.deleteVodTitle(item.id)
    await loadStorage()
  } catch (reason) {
    if (confirmed) ElMessage.error(errorMessage(reason))
  }
}

function previewFromManager(episode: VodEpisodeDraft): void {
  previewEpisode.value = episode
  previewOpen.value = true
}

function errorMessage(reason: unknown): string {
  const value = reason as { response?: { data?: { detail?: unknown } }; message?: string }
  return typeof value.response?.data?.detail === 'string'
    ? value.response.data.detail
    : value.message ?? '操作失败，请重试'
}

async function loadStorage(): Promise<void> {
  const usage = await adminApi.getVodStorageUsage()
  storageBytes.value = usage.usedBytes
  storageEpisodes.value = usage.episodeCount
}

onMounted(async () => {
  if (!store.loaded) await store.loadDraft()
  await loadStorage()
})
</script>

<template>
  <div class="vod-page">
    <PageHeader title="本地资源" description="管理电影、电视剧、综艺、动漫和短剧的本地点播内容。">
      <template #actions>
        <span class="vod-storage">已用 {{ formatBytes(storageBytes) }} · {{ storageEpisodes }} 个视频</span>
        <el-button type="primary" data-testid="add-vod-title" @click="create"><el-icon><Plus /></el-icon>新建节目</el-button>
      </template>
    </PageHeader>

    <div class="vod-toolbar">
      <el-input v-model="search" clearable placeholder="搜索节目名称或简介" data-testid="vod-search" />
      <el-select v-model="category" aria-label="分类筛选">
        <el-option label="全部分类" value="all" />
        <el-option v-for="(label, key) in labels" :key="key" :label="label" :value="key" />
      </el-select>
      <el-segmented v-model="state" :options="[{ label: '全部', value: 'all' }, { label: '已启用', value: 'enabled' }, { label: '已停用', value: 'disabled' }]" />
    </div>

    <section class="data-panel" v-loading="store.loading">
      <div class="vod-table" role="table" aria-label="点播节目列表">
        <div class="vod-table-head" role="row"><span>封面</span><span>节目</span><span>分类</span><span>分集</span><span>总时长</span><span>状态</span><span>更新时间</span><span>操作</span></div>
        <div v-for="item in filtered" :key="item.id" class="vod-table-row" role="row">
          <span class="vod-cover"><img v-if="cover(item)" :src="cover(item)!" alt=""><span v-else><el-icon><VideoPlay /></el-icon></span></span>
          <span class="vod-title-cell"><strong>{{ item.title }}</strong><small>{{ item.introduction || '暂无简介' }}</small></span>
          <span>{{ labels[item.category] }}</span>
          <span>{{ item.episodes.length }} 集</span>
          <span>{{ duration(item) }}</span>
          <button type="button" class="state-toggle" :class="{ active: item.enabled }" :data-testid="`toggle-${item.id}`" @click="toggle(item)">{{ item.enabled ? '已启用' : '已停用' }}</button>
          <span>{{ new Date(item.updatedAt).toLocaleString('zh-CN') }}</span>
          <span class="row-actions">
            <el-tooltip content="编辑节目"><button type="button" class="icon-command" @click="edit(item)"><el-icon><Edit /></el-icon></button></el-tooltip>
            <el-tooltip content="管理分集"><button type="button" class="icon-command" @click="manage(item)"><el-icon><Files /></el-icon></button></el-tooltip>
            <el-tooltip content="预览"><button type="button" class="icon-command" @click="preview(item)"><el-icon><VideoPlay /></el-icon></button></el-tooltip>
            <el-tooltip content="删除"><button type="button" class="icon-command danger-command" :data-testid="`delete-${item.id}`" @click="remove(item)"><el-icon><Delete /></el-icon></button></el-tooltip>
          </span>
        </div>
        <div v-if="filtered.length === 0" class="empty-row">暂无符合条件的点播节目</div>
      </div>
    </section>

    <VodTitleDialog v-model="titleDialogOpen" :value="editing" :assets="store.assets" :saving="saving" @save="save" />
    <VodEpisodeManager v-model="episodeManagerOpen" :title="activeTitle" @preview="previewFromManager" />
    <VodPreviewDialog v-model="previewOpen" :title="activeTitle?.title ?? ''" :episode="previewEpisode" />
  </div>
</template>
