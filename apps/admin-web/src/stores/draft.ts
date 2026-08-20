import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { adminApi } from '@/api/admin'
import type {
  AnnouncementCreate,
  AnnouncementDraft,
  AnnouncementPatch,
  Asset,
  ChannelCreate,
  ChannelDraft,
  ChannelPatch,
  DraftSection,
  DraftSnapshot,
  HotelDraft,
  HotelDraftPatch,
} from '@/types/contracts'

function clone<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T
}

function same(left: unknown, right: unknown): boolean {
  return JSON.stringify(left) === JSON.stringify(right)
}

function upsertById<T extends { id: string }>(items: T[], value: T): T[] {
  const next = clone(items)
  const index = next.findIndex((item) => item.id === value.id)
  if (index === -1) next.push(clone(value))
  else next[index] = clone(value)
  return next
}

export const useDraftStore = defineStore('draft', () => {
  const hotel = ref<HotelDraft | null>(null)
  const channels = ref<ChannelDraft[]>([])
  const announcements = ref<AnnouncementDraft[]>([])
  const assets = ref<Asset[]>([])
  const loading = ref(false)
  const loaded = ref(false)
  const savedDirtySections = ref<DraftSection[]>([])
  const publishedRevision = ref(0)
  let serverDraft: DraftSnapshot | null = null
  let loadPromise: Promise<void> | null = null

  const dirtySections = computed<DraftSection[]>(() => {
    const savedSections = savedDirtySections.value
    if (serverDraft === null || hotel.value === null) return []

    const dirty = new Set<DraftSection>(savedSections)
    if (!same(hotel.value, serverDraft.hotel)) dirty.add('hotel')
    if (!same(channels.value, serverDraft.channels)) dirty.add('channels')
    if (!same(announcements.value, serverDraft.announcements)) dirty.add('announcements')
    return (['hotel', 'channels', 'announcements'] as DraftSection[]).filter((item) =>
      dirty.has(item),
    )
  })

  function currentDraft(): DraftSnapshot | null {
    if (hotel.value === null) return null
    return clone({
      hotel: hotel.value,
      channels: channels.value,
      announcements: announcements.value,
      assets: assets.value,
    })
  }

  function applyDraft(draft: DraftSnapshot): void {
    const value = clone(draft)
    hotel.value = value.hotel
    channels.value = value.channels
    announcements.value = value.announcements
    assets.value = value.assets
  }

  function loadDraft(): Promise<void> {
    if (loadPromise !== null) return loadPromise

    loading.value = true
    savedDirtySections.value = []
    loadPromise = (async () => {
      try {
        const [serverHotel, serverChannels, serverAnnouncements, serverAssets] = await Promise.all([
          adminApi.getHotel(),
          adminApi.listChannels(),
          adminApi.listAnnouncements(),
          adminApi.listAssets(),
        ])
        const draft: DraftSnapshot = {
          hotel: serverHotel,
          channels: serverChannels,
          announcements: serverAnnouncements,
          assets: serverAssets,
        }
        serverDraft = clone(draft)
        applyDraft(draft)
        loaded.value = true
      } finally {
        loading.value = false
        loadPromise = null
      }
    })()
    return loadPromise
  }

  function markSaved(section: DraftSection): void {
    if (!savedDirtySections.value.includes(section)) {
      savedDirtySections.value = [...savedDirtySections.value, section]
    }
  }

  function editHotel(patch: HotelDraftPatch): void {
    if (hotel.value !== null) hotel.value = { ...hotel.value, ...patch }
  }

  function upsertChannel(channel: ChannelDraft): void {
    const index = channels.value.findIndex((item) => item.id === channel.id)
    if (index === -1) channels.value = [...channels.value, clone(channel)]
    else channels.value[index] = clone(channel)
  }

  function upsertAnnouncement(announcement: AnnouncementDraft): void {
    const index = announcements.value.findIndex((item) => item.id === announcement.id)
    if (index === -1) announcements.value = [...announcements.value, clone(announcement)]
    else announcements.value[index] = clone(announcement)
  }

  async function saveHotel(patch: HotelDraftPatch): Promise<HotelDraft> {
    const saved = await adminApi.updateHotel(patch)
    hotel.value = clone(saved)
    if (serverDraft !== null) serverDraft.hotel = clone(saved)
    markSaved('hotel')
    return saved
  }

  async function createChannel(value: ChannelCreate): Promise<ChannelDraft> {
    const saved = await adminApi.createChannel(value)
    upsertChannel(saved)
    if (serverDraft !== null) serverDraft.channels = upsertById(serverDraft.channels, saved)
    markSaved('channels')
    return saved
  }

  async function saveChannel(channelId: string, patch: ChannelPatch): Promise<ChannelDraft> {
    const saved = await adminApi.updateChannel(channelId, patch)
    upsertChannel(saved)
    if (serverDraft !== null) serverDraft.channels = upsertById(serverDraft.channels, saved)
    markSaved('channels')
    return saved
  }

  async function deleteChannel(channelId: string): Promise<void> {
    await adminApi.deleteChannel(channelId)
    channels.value = channels.value.filter((item) => item.id !== channelId)
    if (serverDraft !== null) {
      serverDraft.channels = serverDraft.channels.filter((item) => item.id !== channelId)
    }
    markSaved('channels')
  }

  async function createAnnouncement(value: AnnouncementCreate): Promise<AnnouncementDraft> {
    const saved = await adminApi.createAnnouncement(value)
    upsertAnnouncement(saved)
    if (serverDraft !== null) {
      serverDraft.announcements = upsertById(serverDraft.announcements, saved)
    }
    markSaved('announcements')
    return saved
  }

  async function saveAnnouncement(
    announcementId: string,
    patch: AnnouncementPatch,
  ): Promise<AnnouncementDraft> {
    const saved = await adminApi.updateAnnouncement(announcementId, patch)
    upsertAnnouncement(saved)
    if (serverDraft !== null) {
      serverDraft.announcements = upsertById(serverDraft.announcements, saved)
    }
    markSaved('announcements')
    return saved
  }

  async function deleteAnnouncement(announcementId: string): Promise<void> {
    await adminApi.deleteAnnouncement(announcementId)
    announcements.value = announcements.value.filter((item) => item.id !== announcementId)
    if (serverDraft !== null) {
      serverDraft.announcements = serverDraft.announcements.filter(
        (item) => item.id !== announcementId,
      )
    }
    markSaved('announcements')
  }

  function resetToServerDraft(): void {
    if (serverDraft !== null) applyDraft(serverDraft)
  }

  function markPublished(): void {
    const draft = currentDraft()
    if (draft !== null) serverDraft = draft
    savedDirtySections.value = []
    publishedRevision.value += 1
  }

  return {
    hotel,
    channels,
    announcements,
    assets,
    loading,
    loaded,
    savedDirtySections,
    publishedRevision,
    dirtySections,
    loadDraft,
    editHotel,
    upsertChannel,
    upsertAnnouncement,
    saveHotel,
    createChannel,
    saveChannel,
    deleteChannel,
    createAnnouncement,
    saveAnnouncement,
    deleteAnnouncement,
    resetToServerDraft,
    markPublished,
    updateHotel: editHotel,
    reset: resetToServerDraft,
  }
})
