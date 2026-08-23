import {
  createMemoryHistory,
  createRouter,
  type Router,
  type RouterHistory,
} from 'vue-router'

import AdminLayout from '@/layouts/AdminLayout.vue'
import { useAuthStore } from '@/stores/auth'
import LoginView from '@/views/LoginView.vue'
import PlaceholderView from '@/views/PlaceholderView.vue'
import HotelView from '@/views/HotelView.vue'
import ChannelsView from '@/views/ChannelsView.vue'
import AnnouncementsView from '@/views/AnnouncementsView.vue'
import PublishHistoryView from '@/views/PublishHistoryView.vue'
import DashboardView from '@/views/DashboardView.vue'
import TerminalsView from '@/views/TerminalsView.vue'
import AccountView from '@/views/AccountView.vue'
import VodView from '@/views/VodView.vue'
import RecordingsView from '@/views/RecordingsView.vue'

const protectedPages = [
  { path: 'dashboard', name: 'dashboard', title: '运行概览' },
  { path: 'hotel', name: 'hotel', title: '酒店信息' },
  { path: 'channels', name: 'channels', title: '频道管理' },
  { path: 'vod', name: 'vod', title: '本地资源' },
  { path: 'recordings', name: 'recordings', title: '录像管理' },
  { path: 'announcements', name: 'announcements', title: '公告管理' },
  { path: 'terminals', name: 'terminals', title: '终端管理' },
  { path: 'publish-history', name: 'publish-history', title: '发布记录' },
  { path: 'account', name: 'account', title: '账号安全' },
] as const

const pageComponents = {
  dashboard: DashboardView,
  hotel: HotelView,
  channels: ChannelsView,
  vod: VodView,
  recordings: RecordingsView,
  announcements: AnnouncementsView,
  'publish-history': PublishHistoryView,
  terminals: TerminalsView,
  account: AccountView,
} as const

export function createAppRouter(
  history: RouterHistory = createMemoryHistory(),
): Router {
  const router = createRouter({
    history,
    routes: [
      {
        path: '/login',
        name: 'login',
        component: LoginView,
      },
      {
        path: '/',
        component: AdminLayout,
        meta: { requiresAuth: true },
        redirect: '/dashboard',
        children: protectedPages.map((page) => ({
          path: page.path,
          name: page.name,
          component: page.name in pageComponents
            ? pageComponents[page.name as keyof typeof pageComponents]
            : PlaceholderView,
          meta: { title: page.title },
          props: { title: page.title },
        })),
      },
      { path: '/:pathMatch(.*)*', redirect: '/dashboard' },
    ],
  })

  router.beforeEach(async (to) => {
    if (!to.matched.some((route) => route.meta.requiresAuth)) {
      return true
    }

    const auth = useAuthStore()
    const authenticated = auth.isAuthenticated || (await auth.restoreSession())
    if (!authenticated) {
      return {
        name: 'login',
        query: { redirect: to.fullPath },
      }
    }
    return true
  })

  return router
}
