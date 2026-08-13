<script setup lang="ts">
import { onMounted, ref } from 'vue'

import { adminApi } from '@/api/admin'
import PageHeader from '@/components/PageHeader.vue'
import type { PublishHistoryEntry } from '@/types/contracts'

const items = ref<PublishHistoryEntry[]>([])
const loading = ref(false)

function statusLabel(status: string): string {
  if (status === 'succeeded') return '发布成功'
  if (status === 'rollback_failed') return '发布失败，回滚异常'
  return '发布失败'
}

function formatDate(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
  }).format(new Date(value))
}

onMounted(async () => {
  loading.value = true
  try {
    items.value = await adminApi.listPublishHistory()
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div class="publish-history-page">
    <PageHeader title="发布记录" description="查看统一发布的成功、失败及回滚结果。" />
    <section class="data-panel" v-loading="loading">
      <div class="history-table" role="table" aria-label="发布记录">
        <div class="history-table-head" role="row"><span>版本</span><span>结果</span><span>发布时间</span><span>操作账号</span><span>说明</span></div>
        <div v-for="item in items" :key="item.id" class="history-table-row" role="row">
          <strong>{{ item.version ? `版本 ${item.version}` : '-' }}</strong>
          <span class="history-status" :class="{ success: item.status === 'succeeded', failed: item.status !== 'succeeded' }">{{ statusLabel(item.status) }}</span>
          <span>{{ formatDate(item.createdAt) }}</span>
          <span>{{ item.actorAdminId ?? '系统' }}</span>
          <span class="history-message">{{ item.message || '-' }}</span>
        </div>
        <div v-if="!loading && items.length === 0" class="empty-row">暂无发布记录</div>
      </div>
    </section>
  </div>
</template>
