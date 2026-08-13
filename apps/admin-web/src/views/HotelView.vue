<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { Delete, Plus, Upload } from '@element-plus/icons-vue'

import { adminApi } from '@/api/admin'
import PageHeader from '@/components/PageHeader.vue'
import { useDraftStore } from '@/stores/draft'
import type { Asset, HotelDraftPatch } from '@/types/contracts'

const draftStore = useDraftStore()
const form = reactive<HotelDraftPatch>({
  name: '',
  logoAssetId: null,
  welcomeMessage: '',
  description: '',
  phone: '',
  address: '',
  galleryAssetIds: [],
})
const errors = reactive({ name: '', welcomeMessage: '', image: '' })
const saving = ref(false)
const uploading = ref(false)
const successMessage = ref('')

const logo = computed(() => assetById(form.logoAssetId ?? null))
const gallery = computed(() =>
  (form.galleryAssetIds ?? [])
    .map((id) => assetById(id))
    .filter((item): item is Asset => item !== null),
)

function assetById(id: string | null): Asset | null {
  if (id === null) return null
  return draftStore.assets.find((item) => item.id === id) ?? null
}

function applyHotel(): void {
  if (draftStore.hotel === null) return
  Object.assign(form, {
    name: draftStore.hotel.name,
    logoAssetId: draftStore.hotel.logoAssetId,
    welcomeMessage: draftStore.hotel.welcomeMessage,
    description: draftStore.hotel.description,
    phone: draftStore.hotel.phone,
    address: draftStore.hotel.address,
    galleryAssetIds: [...draftStore.hotel.galleryAssetIds],
  })
}

function validate(): boolean {
  errors.name = form.name?.trim() ? '' : '请输入酒店名称'
  errors.welcomeMessage = form.welcomeMessage?.trim() ? '' : '请输入欢迎语'
  return !errors.name && !errors.welcomeMessage
}

async function save(): Promise<void> {
  successMessage.value = ''
  if (!validate()) return
  saving.value = true
  try {
    await draftStore.saveHotel({
      name: form.name?.trim(),
      logoAssetId: form.logoAssetId,
      welcomeMessage: form.welcomeMessage?.trim(),
      description: form.description?.trim(),
      phone: form.phone?.trim(),
      address: form.address?.trim(),
      galleryAssetIds: [...(form.galleryAssetIds ?? [])],
    })
    applyHotel()
    successMessage.value = '草稿已保存，统一发布后终端生效'
  } finally {
    saving.value = false
  }
}

function validateImage(file: File): boolean {
  errors.image = ''
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) {
    errors.image = '仅支持 JPG、PNG 或 WebP 图片'
    return false
  }
  if (file.size > 5 * 1024 * 1024) {
    errors.image = '图片不能超过 5 MB'
    return false
  }
  return true
}

async function upload(event: Event, kind: 'logo' | 'gallery'): Promise<void> {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !validateImage(file)) return
  uploading.value = true
  try {
    const asset = await adminApi.uploadAsset(file)
    draftStore.assets.push(asset)
    if (kind === 'logo') form.logoAssetId = asset.id
    else form.galleryAssetIds = [...(form.galleryAssetIds ?? []), asset.id]
  } finally {
    uploading.value = false
  }
}

function removeGallery(assetId: string): void {
  form.galleryAssetIds = (form.galleryAssetIds ?? []).filter((id) => id !== assetId)
}

onMounted(async () => {
  if (!draftStore.loaded) await draftStore.loadDraft()
  applyHotel()
})
</script>

<template>
  <div class="hotel-page" v-loading="draftStore.loading">
    <PageHeader title="酒店信息" description="编辑欢迎主页展示的酒店资料与图片。">
      <template #actions>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="draftStore.loading || !draftStore.loaded"
          data-testid="save-hotel"
          @click="save"
        >
          保存草稿
        </el-button>
      </template>
    </PageHeader>

    <div v-if="successMessage" class="form-notice success-notice" role="status">
      {{ successMessage }}
    </div>

    <form class="hotel-form" :class="{ 'form-disabled': draftStore.loading || !draftStore.loaded }" @submit.prevent="save">
      <section class="form-section">
        <div class="section-heading">
          <h2>基本资料</h2>
          <span>带 * 为必填项</span>
        </div>
        <div class="form-grid">
          <label class="field-row">
            <span>酒店名称 *</span>
            <el-input v-model="form.name" :disabled="draftStore.loading || !draftStore.loaded" maxlength="255" data-testid="hotel-name" />
            <small v-if="errors.name" class="field-error">{{ errors.name }}</small>
          </label>
          <label class="field-row">
            <span>联系电话</span>
            <el-input v-model="form.phone" :disabled="draftStore.loading || !draftStore.loaded" maxlength="64" data-testid="hotel-phone" />
          </label>
          <label class="field-row field-wide">
            <span>欢迎语 *</span>
            <el-input
              v-model="form.welcomeMessage"
              :disabled="draftStore.loading || !draftStore.loaded"
              maxlength="500"
              show-word-limit
              data-testid="welcome-message"
            />
            <small v-if="errors.welcomeMessage" class="field-error">
              {{ errors.welcomeMessage }}
            </small>
          </label>
          <label class="field-row field-wide">
            <span>酒店地址</span>
            <el-input v-model="form.address" :disabled="draftStore.loading || !draftStore.loaded" maxlength="500" data-testid="hotel-address" />
          </label>
          <label class="field-row field-wide">
            <span>图文介绍</span>
            <el-input
              v-model="form.description"
              :disabled="draftStore.loading || !draftStore.loaded"
              type="textarea"
              :rows="6"
              resize="vertical"
              data-testid="hotel-description"
            />
          </label>
        </div>
      </section>

      <section class="form-section media-section">
        <div class="section-heading">
          <h2>欢迎页图片</h2>
          <span>JPG、PNG、WebP，单张不超过 5 MB</span>
        </div>
        <div v-if="errors.image" class="form-notice error-notice" role="alert">
          {{ errors.image }}
        </div>

        <div class="media-group">
          <div class="media-label">酒店标志</div>
          <div class="asset-row">
            <div v-if="logo" class="asset-tile logo-tile">
              <img :src="logo.contentUrl" alt="酒店标志" />
              <button type="button" class="asset-remove" title="移除酒店标志" @click="form.logoAssetId = null">
                <el-icon><Delete /></el-icon>
              </button>
            </div>
            <label class="upload-tile" title="上传酒店标志">
              <el-icon><Upload /></el-icon>
              <span>上传标志</span>
              <input
                type="file"
                accept="image/jpeg,image/png,image/webp"
                data-testid="logo-input"
                @change="upload($event, 'logo')"
              />
            </label>
          </div>
        </div>

        <div class="media-group">
          <div class="media-label">酒店图片</div>
          <div class="asset-row gallery-row">
            <div v-for="item in gallery" :key="item.id" class="asset-tile gallery-tile">
              <img :src="item.contentUrl" :alt="`酒店图片 ${item.originalFilename}`" />
              <button
                type="button"
                class="asset-remove"
                :data-testid="`gallery-remove-${item.id}`"
                :title="`移除 ${item.originalFilename}`"
                @click="removeGallery(item.id)"
              >
                <el-icon><Delete /></el-icon>
              </button>
            </div>
            <label class="upload-tile" :class="{ disabled: uploading }" title="添加酒店图片">
              <el-icon><Plus /></el-icon>
              <span>添加图片</span>
              <input
                type="file"
                accept="image/jpeg,image/png,image/webp"
                data-testid="gallery-input"
                :disabled="uploading"
                @change="upload($event, 'gallery')"
              />
            </label>
          </div>
        </div>
      </section>
    </form>
  </div>
</template>
