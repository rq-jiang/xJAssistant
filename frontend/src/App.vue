<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'

const sessions = ref([])
const currentId = ref(null)
const currentSession = ref(null)
const token = ref(sessionStorage.getItem('support-chat-token') || '')
const authMode = ref('login')
const authForm = ref({ username: '', password: '' })
const authenticated = computed(() => Boolean(token.value))
const draft = ref('')
const busy = ref(false)
const error = ref('')
const messagesEl = ref(null)
const canSend = computed(() => draft.value.trim().length > 0 && !busy.value)

async function api(path, options = {}) {
  const response = await fetch(path, {
    headers: { 'Content-Type': 'application/json', ...(token.value ? { Authorization: `Bearer ${token.value}` } : {}), ...options.headers },
    ...options,
  })
  if (!response.ok) {
    const body = await response.json().catch(() => ({}))
    throw new Error(body.message || '请求失败，请稍后重试。')
  }
  return response.status === 204 ? null : response.json()
}

function updateSession(session) {
  currentSession.value = session
  sessions.value = [session, ...sessions.value.filter(item => item.id !== session.id)]
}

async function createSession() {
  try {
    const session = await api('/api/sessions', { method: 'POST', body: '{}' })
    currentId.value = session.id
    updateSession(session)
    error.value = ''
  } catch (e) {
    error.value = e.message
  }
}

async function openSession(id) {
  try {
    const session = await api(`/api/sessions/${id}`)
    currentId.value = session.id
    updateSession(session)
  } catch (e) { error.value = e.message }
}

async function authenticate() {
  error.value = ''
  try {
    const result = await api(`/api/auth/${authMode.value}`, { method: 'POST', body: JSON.stringify(authForm.value) })
    token.value = result.accessToken
    sessionStorage.setItem('support-chat-token', token.value)
    sessions.value = await api('/api/sessions')
    if (sessions.value.length) await openSession(sessions.value[0].id)
  } catch (e) { error.value = e.message }
}

function logout() {
  sessionStorage.removeItem('support-chat-token')
  token.value = ''; currentId.value = null; currentSession.value = null; sessions.value = []
}

async function sendMessage() {
  const content = draft.value.trim()
  if (!content || busy.value) return
  busy.value = true
  error.value = ''
  draft.value = ''
  try {
    if (!currentId.value) {
      const session = await api('/api/sessions', { method: 'POST', body: '{}' })
      currentId.value = session.id
      updateSession(session)
    }
    const session = await api(`/api/sessions/${currentId.value}/messages`, {
      method: 'POST',
      body: JSON.stringify({ content }),
    })
    updateSession(session)
    await nextTick()
    messagesEl.value?.scrollTo({ top: messagesEl.value.scrollHeight, behavior: 'smooth' })
  } catch (e) {
    draft.value = content
    error.value = e.message
  } finally {
    busy.value = false
  }
}

function handleKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    sendMessage()
  }
}

onMounted(async () => {
  if (!token.value) return
  try {
    sessions.value = await api('/api/sessions')
    if (sessions.value.length) await openSession(sessions.value[0].id)
  } catch (e) {
    logout()
    error.value = e.message
  }
})
</script>

<template>
  <main class="workspace">
    <section v-if="!authenticated" class="auth-screen">
      <form class="auth-card" @submit.prevent="authenticate">
        <div class="auth-brand"><span class="brand-mark">C</span><span>专属企业服务</span></div>
        <h1>{{ authMode === 'login' ? '欢迎回来' : '创建服务账户' }}</h1>
        <p class="auth-subtitle">{{ authMode === 'login' ? '登录后继续您的服务咨询' : '注册后即可开始咨询' }}</p>
        <label>用户名<input v-model="authForm.username" autocomplete="username" minlength="3" maxlength="80" required /></label>
        <label>密码<input v-model="authForm.password" :autocomplete="authMode === 'login' ? 'current-password' : 'new-password'" type="password" minlength="8" maxlength="128" required /></label>
        <div v-if="error" class="error-message">{{ error }}</div>
        <button class="auth-submit" type="submit">{{ authMode === 'login' ? '登录' : '注册并登录' }}</button>
        <button class="auth-toggle" type="button" @click="authMode = authMode === 'login' ? 'register' : 'login'; error = ''">{{ authMode === 'login' ? '还没有账户？创建账户' : '已有账户？返回登录' }}</button>
      </form>
    </section>
    <template v-else>
    <header class="topbar">
      <div class="conversation-name">
        <span class="brand-mark">C</span>
        <span>{{ currentSession?.title || '新对话' }}</span>
        <span class="separator"></span>
        <span class="assistant-label"><i></i> 专属服务</span>
      </div>
      <div class="topbar-actions">
        <select v-if="sessions.length > 1" class="session-picker" :value="currentId" aria-label="切换会话" @change="openSession($event.target.value)">
          <option v-for="session in sessions" :key="session.id" :value="session.id">{{ session.title }}</option>
        </select>
        <span class="service-status"><i></i> 服务在线</span>
        <button class="new-conversation" type="button" @click="createSession"><span>＋</span> 新对话</button>
        <button class="logout-button" type="button" @click="logout">退出</button>
      </div>
    </header>

    <section class="conversation" ref="messagesEl">
      <div v-if="!currentSession?.messages?.length" class="empty-state">
        <div class="welcome-kicker"><span></span> 您的企业服务顾问</div>
        <h1>您好，今天<br />有什么可以帮您？</h1>
        <p>关于产品、订单或服务流程，随时向我提问。</p>
        <div class="welcome-note"><span class="note-icon">✦</span><span>专注为您提供清晰、可靠的服务支持</span></div>
      </div>
      <div v-else class="message-list">
        <article
          v-for="message in currentSession.messages"
          :key="message.id"
          class="message-row"
          :class="message.role"
        >
          <div v-if="message.role === 'assistant'" class="message-author">客服助手</div>
          <div class="message-body">{{ message.content }}</div>
        </article>
        <article v-if="busy" class="message-row assistant">
          <div class="message-author">客服助手</div>
          <div class="typing"><i></i><i></i><i></i></div>
        </article>
      </div>
    </section>

    <footer class="composer-area">
      <div v-if="error" class="error-message">{{ error }}</div>
      <form class="composer" @submit.prevent="sendMessage">
        <textarea
          v-model="draft"
          rows="1"
          maxlength="4000"
          placeholder="输入消息…"
          aria-label="输入消息"
          @keydown="handleKeydown"
        ></textarea>
        <div class="composer-bottom">
          <span class="composer-hint">Shift + Enter 换行</span>
          <button class="send-button" type="submit" :disabled="!canSend" aria-label="发送消息">↑</button>
        </div>
      </form>
      <p class="disclaimer"><span>✦</span> 智能助手生成的回答仅供参考，重要事项请以正式确认为准</p>
    </footer>
    </template>
  </main>
</template>
