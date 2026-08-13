<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { Delete, Edit, Plus } from '@element-plus/icons-vue'
import { ElMessageBox } from 'element-plus'

import PageHeader from '@/components/PageHeader.vue'
import { useDraftStore } from '@/stores/draft'
import type { AnnouncementDraft } from '@/types/contracts'

const draftStore = useDraftStore()
const dialogOpen = ref(false)
const saving = ref(false)
const editingId = ref<string | null>(null)
const errors = reactive({ title: '', summary: '', content: '', startsAt: '', endsAt: '' })
const form = reactive({
  title: '', summary: '', content: '', startsAt: '', endsAt: '', sortOrder: 0, enabled: true,
})

function statusOf(item: AnnouncementDraft): string {
  if (!item.enabled) return '已停用'
  const now = Date.now()
  if (now < Date.parse(item.startsAt)) return '未开始'
  if (now >= Date.parse(item.endsAt)) return '已结束'
  return '展示中'
}

function statusTone(item: AnnouncementDraft): string {
  return { 未开始: 'pending', 展示中: 'active', 已结束: 'ended', 已停用: 'disabled' }[statusOf(item)] ?? 'disabled'
}

function formatDate(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hour12: false,
  }).format(new Date(value))
}

function localInput(value: string): string {
  const date = new Date(value)
  const part = (number: number) => String(number).padStart(2, '0')
  return `${date.getFullYear()}-${part(date.getMonth() + 1)}-${part(date.getDate())}T${part(date.getHours())}:${part(date.getMinutes())}`
}

function offsetIso(value: string): string {
  const date = new Date(value)
  const part = (number: number) => String(number).padStart(2, '0')
  const offsetMinutes = -date.getTimezoneOffset()
  const sign = offsetMinutes >= 0 ? '+' : '-'
  const absolute = Math.abs(offsetMinutes)
  return `${value}:00${sign}${part(Math.floor(absolute / 60))}:${part(absolute % 60)}`
}

function openCreate(): void {
  editingId.value = null
  Object.assign(form, {
    title: '', summary: '', content: '', startsAt: '', endsAt: '',
    sortOrder: draftStore.announcements.length + 1, enabled: true,
  })
  clearErrors()
  dialogOpen.value = true
}

function openEdit(item: AnnouncementDraft): void {
  editingId.value = item.id
  Object.assign(form, {
    title: item.title,
    summary: item.summary,
    content: item.content,
    startsAt: localInput(item.startsAt),
    endsAt: localInput(item.endsAt),
    sortOrder: item.sortOrder,
    enabled: item.enabled,
  })
  clearErrors()
  dialogOpen.value = true
}

function clearErrors(): void {
  Object.assign(errors, { title: '', summary: '', content: '', startsAt: '', endsAt: '' })
}

function validate(): boolean {
  clearErrors()
  errors.title = form.title.trim() ? '' : '请输入公告标题'
  errors.summary = form.summary.trim() ? '' : '请输入公告摘要'
  errors.content = form.content.trim() ? '' : '请输入公告正文'
  errors.startsAt = form.startsAt ? '' : '请选择开始时间'
  errors.endsAt = form.endsAt ? '' : '请选择结束时间'
  if (form.startsAt && form.endsAt && Date.parse(form.endsAt) <= Date.parse(form.startsAt)) {
    errors.endsAt = '结束时间必须晚于开始时间'
  }
  return !Object.values(errors).some(Boolean)
}

async function save(): Promise<void> {
  if (!validate()) return
  saving.value = true
  const payload = {
    title: form.title.trim(),
    summary: form.summary.trim(),
    content: form.content.trim(),
    startsAt: offsetIso(form.startsAt),
    endsAt: offsetIso(form.endsAt),
    sortOrder: form.sortOrder,
    enabled: form.enabled,
  }
  try {
    if (editingId.value) await draftStore.saveAnnouncement(editingId.value, payload)
    else await draftStore.createAnnouncement(payload)
    dialogOpen.value = false
  } finally {
    saving.value = false
  }
}

async function toggle(item: AnnouncementDraft): Promise<void> {
  await draftStore.saveAnnouncement(item.id, { enabled: !item.enabled })
}

async function remove(item: AnnouncementDraft): Promise<void> {
  try {
    await ElMessageBox.confirm(`确认删除公告“${item.title}”？`, '删除公告', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
    await draftStore.deleteAnnouncement(item.id)
  } catch {
    // Cancellation is an expected branch.
  }
}

onMounted(async () => {
  if (!draftStore.loaded) await draftStore.loadDraft()
})
</script>

<template>
  <div class="announcements-page">
    <PageHeader title="公告管理" description="维护欢迎主页中的定时公告列表与详情。">
      <template #actions>
        <el-button type="primary" data-testid="add-announcement" @click="openCreate">
          <el-icon><Plus /></el-icon>新建公告
        </el-button>
      </template>
    </PageHeader>

    <section class="data-panel" v-loading="draftStore.loading">
      <div class="announcement-table" role="table" aria-label="公告列表">
        <div class="announcement-table-head" role="row">
          <span>公告</span><span>开始时间</span><span>结束时间</span><span>状态</span><span>排序</span><span>操作</span>
        </div>
        <div v-for="item in draftStore.announcements" :key="item.id" class="announcement-table-row" role="row">
          <span class="announcement-title"><strong>{{ item.title }}</strong><small>{{ item.summary }}</small></span>
          <span>{{ formatDate(item.startsAt) }}</span>
          <span>{{ formatDate(item.endsAt) }}</span>
          <span class="announcement-status" :class="`announcement-status-${statusTone(item)}`">{{ statusOf(item) }}</span>
          <span>{{ item.sortOrder }}</span>
          <span class="row-actions">
            <button type="button" class="state-toggle" :class="{ active: item.enabled }" :data-testid="`toggle-${item.id}`" @click="toggle(item)">{{ item.enabled ? '已启用' : '已停用' }}</button>
            <button type="button" class="icon-command" title="编辑公告" :data-testid="`edit-${item.id}`" @click="openEdit(item)"><el-icon><Edit /></el-icon></button>
            <button type="button" class="icon-command danger-command" title="删除公告" :data-testid="`delete-${item.id}`" @click="remove(item)"><el-icon><Delete /></el-icon></button>
          </span>
        </div>
        <div v-if="draftStore.announcements.length === 0" class="empty-row">暂无公告</div>
      </div>
    </section>

    <el-dialog v-model="dialogOpen" :title="editingId ? '编辑公告草稿' : '新建公告草稿'" width="620px" :teleported="false">
      <form class="announcement-form" @submit.prevent="save">
        <label class="field-row"><span>公告标题 *</span><el-input v-model="form.title" maxlength="255" data-testid="announcement-title" /><small v-if="errors.title" class="field-error">{{ errors.title }}</small></label>
        <label class="field-row"><span>公告摘要 *</span><el-input v-model="form.summary" maxlength="500" data-testid="announcement-summary" /><small v-if="errors.summary" class="field-error">{{ errors.summary }}</small></label>
        <label class="field-row"><span>公告正文 *</span><el-input v-model="form.content" type="textarea" :rows="6" data-testid="announcement-content" /><small v-if="errors.content" class="field-error">{{ errors.content }}</small></label>
        <div class="compact-grid announcement-time-grid">
          <label class="field-row"><span>开始时间 *</span><input v-model="form.startsAt" type="datetime-local" class="native-date-input" data-testid="announcement-start" /><small v-if="errors.startsAt" class="field-error">{{ errors.startsAt }}</small></label>
          <label class="field-row"><span>结束时间 *</span><input v-model="form.endsAt" type="datetime-local" class="native-date-input" data-testid="announcement-end" /><small v-if="errors.endsAt" class="field-error">{{ errors.endsAt }}</small></label>
        </div>
      </form>
      <template #footer>
        <el-button @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="save-announcement" @click="save">保存草稿</el-button>
      </template>
    </el-dialog>
  </div>
</template>
