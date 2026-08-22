import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
  getHotel: vi.fn(),
  listChannels: vi.fn(),
  listAnnouncements: vi.fn(),
  listAssets: vi.fn(),
  listVodTitles: vi.fn(),
  updateHotel: vi.fn(),
  uploadAsset: vi.fn(),
  publish: vi.fn(),
}))

vi.mock('@/api/admin', () => ({ adminApi: api }))

import HotelView from '@/views/HotelView.vue'

const hotel = {
  id: 'hotel-1',
  name: '演示酒店',
  logoAssetId: 'logo-1',
  welcomeMessage: '欢迎入住演示酒店',
  description: '面向内部演示的酒店介绍。',
  phone: '010-12345678',
  address: '北京市演示路 1 号',
  galleryAssetIds: ['gallery-1'],
}

const assets = [
  {
    id: 'logo-1',
    storageKey: 'logo.png',
    originalFilename: 'logo.png',
    contentType: 'image/png',
    sizeBytes: 1024,
    contentUrl: '/api/v1/admin/assets/content/logo.png',
  },
  {
    id: 'gallery-1',
    storageKey: 'lobby.jpg',
    originalFilename: 'lobby.jpg',
    contentType: 'image/jpeg',
    sizeBytes: 2048,
    contentUrl: '/api/v1/admin/assets/content/lobby.jpg',
  },
]

function mountView() {
  return mount(HotelView, {
    global: { plugins: [ElementPlus] },
  })
}

async function setFile(wrapper: ReturnType<typeof mountView>, testId: string, file: File) {
  const input = wrapper.get(`[data-testid="${testId}"]`)
  Object.defineProperty(input.element, 'files', { configurable: true, value: [file] })
  await input.trigger('change')
  await flushPromises()
}

describe('HotelView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    api.getHotel.mockResolvedValue(structuredClone(hotel))
    api.listChannels.mockResolvedValue([])
    api.listAnnouncements.mockResolvedValue([])
    api.listAssets.mockResolvedValue(structuredClone(assets))
    api.listVodTitles.mockResolvedValue([])
    api.updateHotel.mockImplementation(async (patch) => ({ ...hotel, ...patch }))
  })

  it('loads all hotel fields and renders actual asset thumbnails', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect((wrapper.get('[data-testid="hotel-name"]').element as HTMLInputElement).value)
      .toBe('演示酒店')
    expect(wrapper.get('img[alt="酒店标志"]').attributes('src')).toContain('logo.png')
    expect(wrapper.get('img[alt="酒店图片 lobby.jpg"]').attributes('src')).toContain('lobby.jpg')
  })

  it('requires hotel name and welcome message before saving', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="hotel-name"]').setValue('')
    await wrapper.get('[data-testid="welcome-message"]').setValue('')
    await wrapper.get('[data-testid="save-hotel"]').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('请输入酒店名称')
    expect(wrapper.text()).toContain('请输入欢迎语')
    expect(api.updateHotel).not.toHaveBeenCalled()
  })

  it('saves the complete server draft without publishing', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('[data-testid="hotel-name"]').setValue('修改后的酒店')
    await wrapper.get('[data-testid="hotel-phone"]').setValue('400-800-1234')
    await wrapper.get('[data-testid="hotel-address"]').setValue('上海市演示路 8 号')
    await wrapper.get('[data-testid="hotel-description"]').setValue('新的图文介绍')
    await wrapper.get('[data-testid="save-hotel"]').trigger('click')
    await flushPromises()

    expect(api.updateHotel).toHaveBeenCalledWith(expect.objectContaining({
      name: '修改后的酒店',
      welcomeMessage: '欢迎入住演示酒店',
      phone: '400-800-1234',
      address: '上海市演示路 8 号',
      description: '新的图文介绍',
      logoAssetId: 'logo-1',
      galleryAssetIds: ['gallery-1'],
    }))
    expect(api.publish).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('草稿已保存')
  })

  it('rejects invalid images and uploads valid gallery images', async () => {
    const wrapper = mountView()
    await flushPromises()

    await setFile(wrapper, 'gallery-input', new File(['text'], 'note.txt', { type: 'text/plain' }))
    expect(wrapper.text()).toContain('仅支持 JPG、PNG 或 WebP 图片')
    expect(api.uploadAsset).not.toHaveBeenCalled()

    await setFile(
      wrapper,
      'gallery-input',
      new File([new Uint8Array(5 * 1024 * 1024 + 1)], 'large.jpg', { type: 'image/jpeg' }),
    )
    expect(wrapper.text()).toContain('图片不能超过 5 MB')

    const uploaded = {
      id: 'gallery-2',
      storageKey: 'room.webp',
      originalFilename: 'room.webp',
      contentType: 'image/webp',
      sizeBytes: 100,
      contentUrl: '/api/v1/admin/assets/content/room.webp',
    }
    api.uploadAsset.mockResolvedValue(uploaded)
    await setFile(wrapper, 'gallery-input', new File(['image'], 'room.webp', { type: 'image/webp' }))

    expect(api.uploadAsset).toHaveBeenCalledOnce()
    expect(wrapper.get('img[alt="酒店图片 room.webp"]').attributes('src')).toContain('room.webp')
    expect(wrapper.get('[data-testid="gallery-remove-gallery-2"]')).toBeDefined()
  })
})
