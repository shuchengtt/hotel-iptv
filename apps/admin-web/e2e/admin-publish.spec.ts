import { expect, test, type Page } from '@playwright/test'

const hotel = {
  id: 'hotel-1', name: '演示酒店', logo_asset_id: null, welcome_message: '欢迎入住',
  description: '内部演示酒店', phone: '010-12345678', address: '北京市演示路 1 号', gallery_asset_ids: [],
}
const channels = Array.from({ length: 8 }, (_, index) => ({
  id: `channel-${index + 1}`, number: index + 1, name: `CCTV-${index + 1}`,
  slug: `cctv-${index + 1}`, logo_asset_id: null, sort_order: index + 1, enabled: true,
  source_type: 'rtsp', source_url: `rtsp://source.local/live/${index + 1}`,
  source_username: null, source_password: null, source_headers: {}, media_path: `/live/cctv-${index + 1}`,
}))
const announcements: Record<string, unknown>[] = []
let version = 1

async function mockApi(page: Page) {
  await page.route('**/api/v1/admin/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.replace('/api/v1/admin', '')
    const method = request.method()
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

    if (path === '/auth/login' && method === 'POST') return json({ admin_id: 'admin-1', username: 'admin', csrf_token: 'csrf-token' })
    if (path === '/auth/session') return json({ detail: 'unauthorized' }, 401)
    if (path === '/draft/hotel' && method === 'GET') return json(hotel)
    if (path === '/draft/hotel' && method === 'PATCH') { Object.assign(hotel, request.postDataJSON()); return json(hotel) }
    if (path === '/draft/channels' && method === 'GET') return json(channels)
    if (/^\/draft\/channels\/[^/]+$/.test(path) && method === 'PATCH') {
      const item = channels.find((channel) => path.endsWith(channel.id))!
      Object.assign(item, request.postDataJSON())
      return json(item)
    }
    if (path === '/draft/announcements' && method === 'GET') return json(announcements)
    if (path === '/draft/announcements' && method === 'POST') {
      const item = { id: 'announcement-1', ...request.postDataJSON() }
      announcements.push(item)
      return json(item, 201)
    }
    if (path === '/assets') return json([])
    if (path === '/runtime/summary') return json({ channels: { total: 8, running: 8, reconnecting: 0, error: 0 }, paths: { total: 8, ready: 8 }, rtsp_sessions: { total: 100, publishers: 8, readers: 92 }, aggregate_bitrate_bps: 400000000, terminals: { total: 100, online: 98 }, recent_errors: [], generated_at: new Date().toISOString() })
    if (path === '/runtime/streams') return json(channels.map((channel) => ({ channel_id: channel.id, number: channel.number, name: channel.name, media_path: channel.media_path, state: 'running', retry_count: 0, last_error: null, last_started_at: new Date().toISOString(), path_ready: true, publishers: 1, readers: 12 })))
    if (path === '/publish/current') return json({ id: `version-${version}`, version, created_at: new Date().toISOString(), public_payload: { hotel: null, channels: [], announcements: [] } })
    if (path === '/publish' && method === 'POST') { version = 2; return json({ id: 'version-2', version: 2, created_at: new Date().toISOString(), job_id: 'job-2' }) }
    return json({ detail: `Unhandled ${method} ${path}` }, 404)
  })
}

test.beforeEach(async ({ page }) => {
  version = 1
  announcements.length = 0
  await mockApi(page)
})

test('管理员编辑三类草稿并统一发布版本 2', async ({ page }, testInfo) => {
  await page.goto('/login')
  await page.locator('[data-test="username"]').fill('admin')
  await page.locator('[data-test="password"]').fill('correct-password')
  await page.locator('[data-test="login-submit"]').click()
  await expect(page).toHaveURL(/\/dashboard$/)

  await page.getByRole('link', { name: '酒店信息' }).click()
  await page.getByTestId('hotel-name').fill('发布后的演示酒店')
  await page.getByTestId('save-hotel').click()
  await expect(page.getByText('草稿已保存，统一发布后终端生效')).toBeVisible()
  await expect(page.getByText(/待发布：.*酒店信息/)).toBeVisible()

  await page.getByRole('link', { name: '频道管理' }).click()
  await page.getByTestId('edit-channel-1').click()
  await page.getByTestId('channel-source-url').fill('rtsp://192.168.1.20/live/cctv1')
  await page.getByTestId('save-channel').click()
  await expect(page.getByText(/待发布：.*频道配置/)).toBeVisible()

  await page.getByRole('link', { name: '公告管理' }).click()
  await page.getByTestId('add-announcement').click()
  await page.getByTestId('announcement-title').fill('入住提醒')
  await page.getByTestId('announcement-summary').fill('办理入住提醒')
  await page.getByTestId('announcement-content').fill('请携带有效身份证件办理入住。')
  await page.getByTestId('announcement-start').fill('2026-08-14T08:00')
  await page.getByTestId('announcement-end').fill('2026-08-15T08:00')
  await page.getByTestId('save-announcement').click()
  await expect(page.getByText(/待发布：.*公告内容/)).toBeVisible()

  await page.getByTestId('publish-button').click()
  await page.getByRole('button', { name: '确认发布' }).click()
  await expect(page.getByText('版本 2 已发布')).toBeVisible()
  await page.getByRole('link', { name: '运行概览' }).click()
  await expect(page.getByText('当前版本 2')).toBeVisible()

  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
  expect(overflow).toBeLessThanOrEqual(0)
  await page.screenshot({ path: `test-results/${testInfo.project.name}-dashboard.png`, fullPage: true })
})
