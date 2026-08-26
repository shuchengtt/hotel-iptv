<script setup lang="ts">
import {
  Bell,
  Clock,
  DataBoard,
  Film,
  Key,
  Monitor,
  OfficeBuilding,
  User,
  VideoCameraFilled,
  VideoCamera,
} from '@element-plus/icons-vue'
import PublishBar from '@/components/PublishBar.vue'

const navigationGroups = [
  {
    label: '运行状态',
    items: [{ path: '/dashboard', label: '运行概览', icon: DataBoard }],
  },
  {
    label: '频道与内容',
    items: [
      { path: '/hotel', label: '酒店信息', icon: OfficeBuilding },
      { path: '/channels', label: '频道管理', icon: VideoCamera },
      { path: '/vod', label: '本地资源', icon: Film },
      { path: '/announcements', label: '公告管理', icon: Bell },
    ],
  },
  {
    label: '运维与监控',
    items: [
      { path: '/recordings', label: '录像管理', icon: VideoCameraFilled },
      { path: '/terminals', label: '终端管理', icon: Monitor },
    ],
  },
  {
    label: '系统管理',
    items: [
      { path: '/publish-history', label: '发布记录', icon: Clock },
      { path: '/account', label: '账号安全', icon: Key },
    ],
  },
]
</script>

<template>
  <div class="admin-shell">
    <aside class="admin-sidebar" aria-label="主导航">
      <div class="brand-block">
        <img
          class="brand-mark"
          src="/brand/iptv-logo.png"
          alt=""
          aria-hidden="true"
        >
        <div>
          <strong>酒店 IPTV</strong>
          <span>管理控制台</span>
        </div>
      </div>

      <nav class="side-navigation">
        <section v-for="group in navigationGroups" :key="group.label" class="navigation-group">
          <h2>{{ group.label }}</h2>
          <RouterLink
            v-for="item in group.items"
            :key="item.path"
            :to="item.path"
            class="nav-item"
          >
            <el-icon><component :is="item.icon" /></el-icon>
            <span>{{ item.label }}</span>
          </RouterLink>
        </section>
      </nav>

      <div class="deployment-card">
        <div class="deployment-note">
          <span class="status-dot" aria-hidden="true" />
          单机演示环境
        </div>
        <div class="operator-note"><el-icon><User /></el-icon>操作员：管理员</div>
      </div>
    </aside>

    <main class="admin-content">
      <section class="content-body">
        <RouterView />
      </section>
      <PublishBar />
    </main>
  </div>
</template>
