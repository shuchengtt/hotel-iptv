import { onMounted, onUnmounted } from 'vue'

export function useVisiblePolling(refresh: () => Promise<void>, intervalMs = 10_000): void {
  let timer: ReturnType<typeof setInterval> | null = null

  function stop(): void {
    if (timer !== null) clearInterval(timer)
    timer = null
  }

  function start(): void {
    stop()
    if (document.visibilityState === 'hidden') return
    timer = setInterval(() => void refresh(), intervalMs)
  }

  function visibilityChanged(): void {
    if (document.visibilityState === 'hidden') stop()
    else {
      void refresh()
      start()
    }
  }

  onMounted(() => {
    document.addEventListener('visibilitychange', visibilityChanged)
    void refresh()
    start()
  })
  onUnmounted(() => {
    stop()
    document.removeEventListener('visibilitychange', visibilityChanged)
  })
}
