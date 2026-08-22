<script setup lang="ts">
import { reactive, ref, watch } from 'vue'

import type { Asset, VodCategory, VodTitleCreate, VodTitleDraft } from '@/types/contracts'

const props = defineProps<{
  modelValue: boolean
  value: VodTitleDraft | null
  assets: Asset[]
  saving: boolean
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  save: [value: VodTitleCreate]
}>()

const categories: Array<{ value: VodCategory; label: string }> = [
  { value: 'movie', label: '电影' },
  { value: 'tv_series', label: '电视剧' },
  { value: 'variety', label: '综艺' },
  { value: 'animation', label: '动漫' },
  { value: 'short_drama', label: '短剧' },
]
const error = ref('')
const form = reactive<VodTitleCreate>({
  title: '', category: 'movie', coverAssetId: null, introduction: '', sortOrder: 0, enabled: false,
})

watch(() => [props.modelValue, props.value] as const, ([open, value]) => {
  if (!open) return
  Object.assign(form, value
    ? {
        title: value.title, category: value.category, coverAssetId: value.coverAssetId,
        introduction: value.introduction, sortOrder: value.sortOrder, enabled: value.enabled,
      }
    : {
        title: '', category: 'movie', coverAssetId: null, introduction: '',
        sortOrder: 0, enabled: false,
      })
  error.value = ''
}, { immediate: true })

function submit(): void {
  if (!form.title.trim()) {
    error.value = '请输入节目名称'
    return
  }
  emit('save', { ...form, title: form.title.trim(), introduction: form.introduction.trim() })
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="value ? '编辑点播节目' : '新建点播节目'"
    width="620px"
    :teleported="false"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <form class="vod-title-form" @submit.prevent="submit">
      <label class="field-row">
        <span>节目名称 *</span>
        <el-input v-model="form.title" maxlength="255" data-testid="vod-title-name" />
        <small v-if="error" class="field-error">{{ error }}</small>
      </label>
      <div class="compact-grid">
        <label class="field-row">
          <span>分类</span>
          <el-select v-model="form.category">
            <el-option v-for="item in categories" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
        <label class="field-row">
          <span>排序</span>
          <el-input-number v-model="form.sortOrder" :min="0" />
        </label>
      </div>
      <label class="field-row">
        <span>封面图片</span>
        <el-select v-model="form.coverAssetId" clearable placeholder="不设置封面">
          <el-option v-for="asset in assets" :key="asset.id" :label="asset.originalFilename" :value="asset.id" />
        </el-select>
      </label>
      <label class="field-row">
        <span>内容简介</span>
        <el-input v-model="form.introduction" type="textarea" :rows="5" />
      </label>
      <el-checkbox v-model="form.enabled">启用节目</el-checkbox>
    </form>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="save-vod-title" @click="submit">保存草稿</el-button>
    </template>
  </el-dialog>
</template>
