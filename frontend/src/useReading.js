import { nextTick, onUnmounted, ref, watch } from 'vue'
import { canCopy, nearEnd } from './presentation.js'

export function useReading(container, sessionId, session) {
  const following = ref(true)
  const feedback = ref(null)
  let frame, revision = 0, copyAttempt = 0
  function invalidate() {
    revision++
    feedback.value = null
    cancelAnimationFrame(frame)
    frame = null
  }
  function scrollAfterUpdate() {
    if (!following.value || frame != null) return
    const current = revision
    nextTick(() => {
      if (current !== revision || frame != null) return
      frame = requestAnimationFrame(() => {
        frame = null
        const el = container.value
        if (following.value && el) el.scrollTop = el.scrollHeight
      })
    })
  }
  function latest() {
    following.value = true
    scrollAfterUpdate()
  }
  function startReading() {
    invalidate()
    latest()
  }
  function onScroll(event) {
    following.value = nearEnd(event.currentTarget)
  }
  async function copyAnswer(id) {
    const message = session.value?.messages.find(m => m.id === id)
    if (!canCopy(message)) return
    const current = revision, attempt = ++copyAttempt
    let text = '已复制'
    try {
      await navigator.clipboard.writeText(message.content)
    } catch {
      text = '请选中正文手动复制'
    }
    if (current === revision && attempt === copyAttempt) feedback.value = { id, text }
  }
  watch(sessionId, startReading, { flush: 'sync' })
  onUnmounted(invalidate)
  return { following, feedback, scrollAfterUpdate, latest, startReading, onScroll, copyAnswer }
}
