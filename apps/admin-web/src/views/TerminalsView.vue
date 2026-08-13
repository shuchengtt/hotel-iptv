<script setup lang="ts">
import { computed, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'

import { adminApi } from '@/api/admin'
import PageHeader from '@/components/PageHeader.vue'
import { useVisiblePolling } from '@/composables/useVisiblePolling'
import type { TerminalStatus } from '@/types/contracts'

const terminals = ref<TerminalStatus[]>([])
const loading = ref(false)
let refreshPromise: Promise<void> | null = null
const onlineCount = computed(() => terminals.value.filter((item) => item.online).length)

function refresh(): Promise<void> {
  if (refreshPromise) return refreshPromise
  loading.value = true
  refreshPromise = adminApi.listTerminals()
    .then((items) => { terminals.value = items })
    .finally(() => { loading.value = false; refreshPromise = null })
  return refreshPromise
}

function formatDate(value: string | null): string {
  if (!value) return '从未上线'
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
  }).format(new Date(value))
}

useVisiblePolling(refresh)
</script>

<template>
  <div class="terminals-page">
    <PageHeader title="终端管理" description="查看自动注册的 Android 机顶盒与配置版本。">
      <template #actions><el-button data-testid="refresh-terminals" :loading="loading" @click="refresh"><el-icon><Refresh /></el-icon>刷新</el-button></template>
    </PageHeader>
    <div class="terminal-summary"><span>已注册<strong>{{ terminals.length }}</strong></span><span>在线<strong>{{ onlineCount }}</strong></span><span>离线<strong>{{ terminals.length - onlineCount }}</strong></span></div>
    <section class="data-panel">
      <div class="terminal-table" role="table">
        <div class="terminal-table-head" role="row"><span>安装标识</span><span>状态</span><span>IP 地址</span><span>系统 / 应用</span><span>配置</span><span>当前频道</span><span>最后心跳</span></div>
        <div v-for="item in terminals" :key="item.deviceId" class="terminal-table-row" role="row">
          <span><strong>{{ item.installationId }}</strong><small>{{ item.deviceId }}</small></span>
          <span class="terminal-state" :class="{ online: item.online }">{{ item.online ? '在线' : '离线' }}</span>
          <span>{{ item.ipAddress ?? '-' }}</span><span>Android {{ item.androidVersion ?? '-' }}<small>应用 {{ item.appVersion ?? '-' }}</small></span>
          <span>{{ item.configurationVersion ? `配置版本 ${item.configurationVersion}` : '未获取配置' }}</span>
          <span>{{ item.currentChannelId ?? '-' }}</span><span>{{ formatDate(item.lastSeenAt) }}</span>
        </div>
        <div v-if="terminals.length === 0" class="empty-row">暂无已注册终端</div>
      </div>
    </section>
  </div>
</template>
