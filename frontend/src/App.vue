<script setup>
import HandoffPanel from './HandoffPanel.vue'
import OrderChoice from './OrderChoice.vue'
import { matchItems } from './aftercareMatch.js'
import Aftercare from './Aftercare.vue'
import Access from './Access.vue'
import Diagnostics from './Diagnostics.vue'
import { canCopy } from './presentation.js'
import { useReading } from './useReading.js'
import { computed, nextTick, onMounted, ref, watch } from 'vue'

const props = defineProps({ initialNotice: { type: String, default: '' } })
const emit = defineEmits(['logout'])
const aftercare = ref(null)
const handoff = ref(null)
const canTransfer = ref(false)
const transferFailure = ref(false)
const choice = ref(null)
let turn = 0
async function suggestOrder(session, text, requestTurn) {
  const question = session.messages.at(-2)
  const reply = session.messages.at(-1)
  const intent = question?.content.match(/^【模拟订单】(退货|换货)咨询$/)
  if (!intent || !reply.content.startsWith('【模拟订单】请核对要办理')) return
  const kind = intent[1] === '退货' ? 'RETURN' : 'EXCHANGE'
  const result = { id:reply.id, rows:[], error:'' }
  try {
    const base = '/api/sessions/'+session.id+'/aftercare'
    const info = await api(base)
    if (!info.enabled || !info.write) result.error = '当前账号暂不能办理售后，请联系人工客服。'
    else result.rows = matchItems(text, kind, await api(base+'/items'), true)
  } catch { result.error = '暂时无法查询售后商品，请稍后再试。' }
  if (turn === requestTurn && currentId.value === session.id) choice.value = result
}
const sessionLifetime = new AbortController()
const sessions = ref([])
const currentId = ref(null)
const currentSession = ref(null)
const historyOpen = ref(false)
const token = ref(sessionStorage.getItem('support-chat-token') || '')
const userRole = ref(sessionStorage.getItem('support-chat-role') || '')
const diagnosticsEnabled = import.meta.env.VITE_DIAGNOSTICS_ENABLED !== 'false'
const view = ref(location.pathname === '/access' ? 'access' : location.pathname === '/knowledge' ? 'knowledge' :
  diagnosticsEnabled && location.pathname === '/diagnostics' ? 'diagnostics' : 'chat')
const authMode = ref('login')
const authForm = ref({ username: '', password: '' })
const authenticated = computed(() => Boolean(token.value) && (view.value === 'chat' || userRole.value === 'ADMIN'))
const draft = ref('')
const busy = ref(false)
const streamingResponse = ref(false)
const error = ref(props.initialNotice)
const messagesEl = ref(null)
const { following, feedback, scrollAfterUpdate, latest, startReading, onScroll, copyAnswer } =
  useReading(messagesEl, currentId, currentSession)
watch(currentId, () => {
  choice.value = null
  canTransfer.value = false
}, { flush: 'sync' })
const canSend = computed(() => draft.value.trim().length > 0 && !busy.value)
const knowledgeBases = ref([])
const selectedKnowledgeBaseId = ref('')
const documents = ref([])
const creatingKnowledgeBase = ref(false)
const knowledgeForm = ref({ name: '', description: '' })
const uploadFile = ref(null)
const knowledgeBusy = ref(false)

function documentStatusClass(doc) {
  const status = doc.versionStatus || doc.jobStatus || 'QUEUED'
  return status === 'READY' || status === 'PUBLISHED' || status === 'SUCCEEDED' ? 'completed' : status.toLowerCase()
}

function documentStatusLabel(doc) {
  const status = doc.versionStatus || doc.jobStatus || 'QUEUED'
  if (status === 'PROCESSING') {
    return ({ PARSE: '解析中', CHUNK: '切片中', EMBED: '向量化中', INDEX: '索引中' })[doc.stage] || '处理中'
  }
  return ({ QUEUED: '排队中', SUCCEEDED: '已完成', READY: '待发布', PUBLISHED: '已发布', FAILED: '入库失败', UPLOADED: '待处理', SUPERSEDED: '历史版本' })[status] || status
}

function setView(next) {
  if (next === 'chat' && token.value && view.value !== 'chat') {
    location.replace('/')
    return
  }
  view.value = next
  history.replaceState({}, '', next === 'chat' ? '/' : '/' + next)
  error.value = ''
  if (token.value && next === 'knowledge' && userRole.value === 'ADMIN') loadKnowledgeBases()
}

function expireSessionOnUnauthorized(path, response, requestToken) {
  if (response.status !== 401 || !requestToken || path.startsWith('/api/auth/')) return false
  logout(failureMessage({ message: '会话已过期，请重新登录。' }, response.headers.get('X-Trace-Id')))
  return true
}

function failureMessage(body, traceId) {
  const message = body.message || '服务暂时不可用，请稍后重试。'
  const trace = body.traceId || traceId
  return trace ? `${message}（追踪编号 ${trace}）` : message
}

async function request(path, options) {
  try {
    const signal = AbortSignal.any([sessionLifetime.signal, options.signal])
    const response = await fetch(path, { ...options, signal })
    sessionLifetime.signal.throwIfAborted()
    return response
  } catch (e) {
    if (options.signal?.reason?.name === 'TimeoutError') throw new Error('请求超时，请刷新确认操作结果。')
    if (options.signal?.aborted) throw e
    throw new Error('无法连接服务，请检查网络后重试。')
  }
}

async function api(path, options = {}) {
  const requestToken = token.value
  const headers = { ...(requestToken ? { Authorization: `Bearer ${requestToken}` } : {}), ...options.headers }
  if (!(options.body instanceof FormData) && options.body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await request(path, {
    signal: AbortSignal.timeout(options.body instanceof FormData ? 120000 : 20000),
    headers,
    ...options,
  })
  if (expireSessionOnUnauthorized(path, response, requestToken)) throw new Error(error.value)
  if (!response.ok) {
    const body = await response.json().catch(() => ({}))
    throw Object.assign(new Error(failureMessage(body, response.headers.get('X-Trace-Id'))), { status: response.status })
  }
  const result = response.status === 204 ? null : await response.json()
  sessionLifetime.signal.throwIfAborted()
  return result
}

function updateSession(session) {
  currentSession.value = session
  if (session.id) sessionStorage.setItem('support-chat-active-session-id', session.id)
  sessions.value = [...sessions.value.filter(item => item.id !== session.id), session]
    .sort((left, right) => new Date(right.updatedAt) - new Date(left.updatedAt))
}

function sessionUpdatedLabel(session) {
  if (!session.updatedAt) return ''
  return new Date(session.updatedAt).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })
}

let navigation = 0
function hideSession(id) {
  sessions.value = sessions.value.filter(s => s.id !== id)
  if (currentId.value === id) {
    currentSession.value = null
    currentId.value = null
  }
}

async function createSession() {
  if (busy.value) return
  const attempt = ++navigation
  if (currentSession.value && !currentSession.value.messages?.length) {
    error.value = '当前已经在新会话中，无需重复开启。'
    historyOpen.value = false
    return
  }
  try {
    const session = await api('/api/sessions', { method: 'POST', body: '{}' })
    if (attempt !== navigation) return
    currentId.value = session.id
    updateSession(session)
    historyOpen.value = false
    error.value = ''
  } catch (e) {
    if (attempt === navigation) error.value = e.message
  }
}

async function openSession(id) {
  if (busy.value) return
  const attempt = ++navigation
  try {
    const session = await api(`/api/sessions/${id}`)
    if (attempt !== navigation) return
    error.value = ''
    startReading()
    choice.value = null
    currentId.value = session.id
    updateSession(session)
    historyOpen.value = false
  } catch (e) {
    if (attempt !== navigation) return
    if (e.status === 403) hideSession(id)
    error.value = e.message
  }
}

async function authenticate() {
  error.value = ''
  try {
    const result = await api(`/api/auth/${authMode.value}`, { method: 'POST', body: JSON.stringify(authForm.value) })
    authForm.value = { username: '', password: '' }
    if (view.value !== 'chat' && result.role !== 'ADMIN') {
      throw new Error('该账户没有管理员权限，请使用管理员账户登录。')
    }
    token.value = result.accessToken
    userRole.value = result.role
    sessionStorage.setItem('support-chat-token', token.value)
    sessionStorage.setItem('support-chat-role', userRole.value)
    if (['access','diagnostics'].includes(view.value)) return
    if (view.value === 'knowledge') await loadKnowledgeBases()
    else {
      sessions.value = await api('/api/sessions')
      const rememberedId = sessionStorage.getItem('support-chat-active-session-id')
      const rememberedSession = sessions.value.find(item => item.id === rememberedId)
      const latestSession = sessions.value[0]
      const reusableSession = rememberedSession || latestSession
      if (reusableSession && !reusableSession.messages?.length) {
        currentId.value = reusableSession.id
        updateSession(reusableSession)
      } else {
        const freshSession = await api('/api/sessions', { method: 'POST', body: '{}' })
        currentId.value = freshSession.id
        updateSession(freshSession)
      }
    }
  } catch (e) { error.value = e.message }
}

function logout(message = '') {
  if (sessionLifetime.signal.aborted) return
  sessionLifetime.abort()
  stopStream()
  sessionStorage.removeItem('support-chat-token')
  sessionStorage.removeItem('support-chat-role')
  token.value = ''
  error.value = message
  emit('logout', message)
}

async function loadKnowledgeBases() {
  knowledgeBusy.value = true
  try {
    knowledgeBases.value = await api('/api/admin/knowledge-bases')
    if (!knowledgeBases.value.some(item => item.id === selectedKnowledgeBaseId.value)) selectedKnowledgeBaseId.value = knowledgeBases.value[0]?.id || ''
    await loadDocuments()
  } catch (e) { error.value = e.message }
  finally { knowledgeBusy.value = false }
}

async function loadDocuments() {
  if (!selectedKnowledgeBaseId.value) { documents.value = []; return }
  documents.value = await api(`/api/admin/knowledge-bases/${selectedKnowledgeBaseId.value}/documents`)
}

async function refreshDocuments() {
  try { await loadDocuments() } catch (e) { error.value = e.message }
}

async function retryIngestion(doc) {
  if (knowledgeBusy.value || !doc.latestJobId) return
  knowledgeBusy.value = true
  error.value = ''
  try {
    await api(`/api/admin/knowledge-ingestion-jobs/${doc.latestJobId}/retry`, { method: 'POST' })
    await loadDocuments()
  } catch (e) { error.value = e.message }
  finally { knowledgeBusy.value = false }
}

async function publishDocumentVersion(doc) {
  if (!selectedKnowledgeBaseId.value || !doc.latestVersion) return
  knowledgeBusy.value = true; error.value = ''
  try {
    await api(`/api/admin/knowledge-bases/${selectedKnowledgeBaseId.value}/documents/${doc.id}/versions/${doc.latestVersionId}/publish`, { method: 'POST' })
    await loadDocuments()
  } catch (e) { error.value = e.message }
  finally { knowledgeBusy.value = false }
}

async function createKnowledgeBase() {
  knowledgeBusy.value = true; error.value = ''
  try {
    const created = await api('/api/admin/knowledge-bases', { method: 'POST', body: JSON.stringify(knowledgeForm.value) })
    knowledgeForm.value = { name: '', description: '' }; creatingKnowledgeBase.value = false
    await loadKnowledgeBases(); selectedKnowledgeBaseId.value = created.id; await loadDocuments()
  } catch (e) { error.value = e.message }
  finally { knowledgeBusy.value = false }
}

async function uploadDocument() {
  if (!uploadFile.value || !selectedKnowledgeBaseId.value) return
  const body = new FormData(); body.append('file', uploadFile.value)
  knowledgeBusy.value = true; error.value = ''
  try {
    await api(`/api/admin/knowledge-bases/${selectedKnowledgeBaseId.value}/documents`, { method: 'POST', body })
    uploadFile.value = null
    const input = document.querySelector('#knowledge-file'); if (input) input.value = ''
    await loadDocuments()
  } catch (e) { error.value = e.message }
  finally { knowledgeBusy.value = false }
}

let activeStream
function stopStream() {
  activeStream?.abort()
}

async function sendMessage() {
  const content = draft.value.trim()
  if (!content || busy.value) return
  navigation++
  const requestTurn = ++turn
  startReading()
  transferFailure.value = false
  choice.value = null
  const previousSession = currentSession.value
  const previousId = currentId.value
  const optimisticMessage = {
    id: `pending-${crypto.randomUUID()}`,
    role: 'user',
    content,
    createdAt: new Date().toISOString(),
    citations: [],
  }
  busy.value = true
  streamingResponse.value = false
  error.value = ''
  draft.value = ''
  const now = new Date().toISOString()
  if (currentId.value) {
    const baseSession = currentSession.value || {
      id: currentId.value,
      title: '新对话',
      createdAt: now,
      updatedAt: now,
      messages: [],
    }
    updateSession({ ...baseSession, messages: [...baseSession.messages, optimisticMessage] })
  } else {
    currentSession.value = {
      id: null,
      title: content.length > 80 ? `${content.slice(0, 80)}…` : content,
      createdAt: now,
      updatedAt: now,
      messages: [optimisticMessage],
    }
  }
  const controller = new AbortController()
  activeStream = controller
  let traceId
  const deadline = setTimeout(() => controller.abort(new DOMException('超时', 'TimeoutError')), 430000)
  let streamReader = null
  let assistantAdded = false
  let finalSession = null
  const assistantMessage = {
    id: `pending-${crypto.randomUUID()}`,
    role: 'assistant',
    content: '',
    createdAt: new Date().toISOString(),
    citations: [],
  }
  try {
    await nextTick()
    scrollAfterUpdate()
    if (!currentId.value) {
      const session = await api('/api/sessions', { method: 'POST', body: '{}' })
      currentId.value = session.id
      updateSession({ ...session, messages: [...session.messages, optimisticMessage] })
    }
    controller.signal.throwIfAborted()
    const streamPath = `/api/sessions/${currentId.value}/messages/stream`
    const requestToken = token.value
    const response = await request(streamPath, {
      signal: controller.signal,
      method: 'POST',
      headers: {
        Authorization: `Bearer ${requestToken}`,
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
      },
      body: JSON.stringify({ content }),
    })
    traceId = response.headers.get('X-Trace-Id')
    if (expireSessionOnUnauthorized(streamPath, response, requestToken)) throw new Error(error.value)
    if (!response.ok) {
      const body = await response.json().catch(() => ({}))
      throw Object.assign(new Error(failureMessage(body, response.headers.get('X-Trace-Id'))), { status: response.status })
    }
    if (!response.body) throw new Error('浏览器不支持读取流式响应。')

    streamReader = response.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    const handleFrame = (frame) => {
      let eventName = 'message'
      const dataLines = []
      for (const line of frame.split('\n')) {
        if (line.startsWith('event:')) eventName = line.slice(6).trim()
        else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
      }
      if (!dataLines.length) return
      const payload = JSON.parse(dataLines.join('\n'))
      if (eventName === 'delta') {
        if (!assistantAdded) {
          assistantAdded = true
          streamingResponse.value = true
          currentSession.value = {
            ...currentSession.value,
            messages: [...currentSession.value.messages, assistantMessage],
          }
        }
        const message = currentSession.value.messages.find(item => item.id === assistantMessage.id)
        if (message) message.content += payload.content || ''
        scrollAfterUpdate()
      } else if (eventName === 'done') {
        finalSession = payload
      } else if (eventName === 'error') {
        throw new Error(failureMessage(payload, traceId))
      }
    }

    while (true) {
      const { value, done } = await streamReader.read()
      buffer += decoder.decode(value, { stream: !done }).replace(/\r\n/g, '\n')
      let frameEnd = buffer.indexOf('\n\n')
      while (frameEnd >= 0) {
        handleFrame(buffer.slice(0, frameEnd))
        buffer = buffer.slice(frameEnd + 2)
        frameEnd = buffer.indexOf('\n\n')
      }
      if (done) break
    }
    if (buffer.trim()) handleFrame(buffer)
    if (!finalSession) throw new Error('流式响应意外中断，请稍后重试。')
    updateSession(finalSession)
    scrollAfterUpdate()
    await suggestOrder(finalSession, content, requestTurn)
    await nextTick()
    scrollAfterUpdate()
  } catch (e) {
    clearTimeout(deadline)
    activeStream = null
    if (streamReader) await streamReader.cancel().catch(() => {})
    let reason = e.message
    if (controller.signal.aborted) {
      reason = controller.signal.reason?.name === 'TimeoutError' ? '等待回答超时，请稍后查看会话。' : '已停止接收回答。'
    } else if (e instanceof TypeError || e instanceof SyntaxError) {
      reason = '回答传输中断，请稍后查看会话。'
    }
    if (traceId && !reason.includes(traceId)) reason = failureMessage({ message: reason }, traceId)
    if (!token.value) {
      currentId.value = null
      currentSession.value = null
      sessions.value = []
    } else if (e.status === 403) {
      hideSession(currentId.value)
    } else if (currentId.value) {
      try {
        const savedSession = await api(`/api/sessions/${currentId.value}`)
        updateSession(savedSession)
        const lastMessage = savedSession.messages.at(-1)
        if (lastMessage?.role !== 'user' || lastMessage.content !== content) draft.value ||= content
      } catch (recoveryError) {
        if (recoveryError.status === 403) hideSession(currentId.value)
        else if (token.value) {
          currentSession.value = {
            ...currentSession.value,
            messages: currentSession.value.messages.filter(message => message.id !== optimisticMessage.id && message.id !== assistantMessage.id),
          }
          draft.value ||= content
        }
      }
    } else {
      currentId.value = previousId
      currentSession.value = previousSession
      draft.value ||= content
    }
    transferFailure.value = !controller.signal.aborted || controller.signal.reason?.name === 'TimeoutError'
    error.value = !token.value && error.value ? error.value : reason
  } finally {
    activeStream = null
    clearTimeout(deadline)
    scrollAfterUpdate()
    busy.value = false
    streamingResponse.value = false
  }
}

function handleKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    sendMessage()
  }
}

onMounted(async () => {
  if (!token.value || ['access','diagnostics'].includes(view.value)) return
  if (view.value === 'knowledge') {
    if (userRole.value !== 'ADMIN') { logout(); return }
    try { await loadKnowledgeBases() } catch (e) { logout(e.message) }
    return
  }
  try {
    sessions.value = await api('/api/sessions')
    const rememberedId = sessionStorage.getItem('support-chat-active-session-id')
    const rememberedSession = sessions.value.find(item => item.id === rememberedId)
    if (rememberedSession) await openSession(rememberedSession.id)
    else if (sessions.value.length) await openSession(sessions.value[0].id)
  } catch (e) {
    logout(e.message)
  }
})
</script>

<template>
  <main class="workspace">
    <section v-if="!token || (view !== 'chat' && userRole !== 'ADMIN')" class="auth-screen">
      <form class="auth-card" @submit.prevent="authenticate">
        <div class="auth-brand"><span class="brand-mark">{{ view !== 'chat' ? 'K' : 'C' }}</span><span>{{ view !== 'chat' ? '企业管理' : '专属企业服务' }}</span></div>
        <h1>{{ view !== 'chat' ? '管理员登录' : (authMode === 'login' ? '欢迎回来' : '创建服务账户') }}</h1>
        <p class="auth-subtitle">{{ view !== 'chat' ? '仅管理员账户可进入管理页面' : (authMode === 'login' ? '登录后继续您的服务咨询' : '注册后即可开始咨询') }}</p>
        <label>用户名<input v-model="authForm.username" autocomplete="username" minlength="3" maxlength="80" required /></label>
        <label>密码<input v-model="authForm.password" :autocomplete="authMode === 'login' ? 'current-password' : 'new-password'" type="password" minlength="8" maxlength="128" required /></label>
        <div v-if="error" class="error-message" role="alert">{{ error }}</div>
        <button class="auth-submit" type="submit">{{ view !== 'chat' || authMode === 'login' ? '登录' : '注册并登录' }}</button>
        <button v-if="view === 'chat'" class="auth-toggle" type="button" @click="authMode = authMode === 'login' ? 'register' : 'login'; error = ''">{{ authMode === 'login' ? '还没有账户？创建账户' : '已有账户？返回登录' }}</button>
        <button v-if="view !== 'chat'" class="auth-toggle" type="button" @click="setView('chat')">返回客服问答</button>
      </form>
    </section>
    <Access v-else-if="view === 'access'" :api="api" @back="setView('chat')" @knowledge="setView('knowledge')" @logout="logout()" />
    <Diagnostics v-else-if="view === 'diagnostics'" :api="api" @back="setView('chat')" @logout="logout()" />
    <template v-else-if="view === 'knowledge'">
      <header class="topbar"><div class="conversation-name"><span class="brand-mark">K</span><span>知识库管理</span><span class="admin-badge">管理员</span></div><div class="topbar-actions"><button class="new-conversation" @click="setView('chat')">客服问答</button><button class="logout-button" @click="logout()">退出</button></div></header>
      <section class="knowledge-page">
        <div class="knowledge-heading"><div><div class="welcome-kicker"><span></span> KNOWLEDGE CONSOLE</div><h1>企业知识库</h1><p>新库默认无人可读。发布后请到<a href="/access" @click.prevent="setView('access')">组织与权限</a>配置阅读范围。</p></div><button class="primary-action" @click="creatingKnowledgeBase = !creatingKnowledgeBase">＋ 新建知识库</button></div>
        <form v-if="creatingKnowledgeBase" class="knowledge-create" @submit.prevent="createKnowledgeBase"><label>知识库名称<input v-model="knowledgeForm.name" maxlength="120" placeholder="例如：产品与服务手册" required /></label><label>描述<textarea v-model="knowledgeForm.description" maxlength="2000" rows="2" placeholder="说明知识库适用的业务范围（选填）"></textarea></label><div class="form-actions"><button type="button" class="secondary-action" @click="creatingKnowledgeBase = false">取消</button><button class="primary-action" :disabled="knowledgeBusy">创建知识库</button></div></form>
        <div v-if="error" class="error-message" role="alert">{{ error }}</div>
        <div class="knowledge-layout">
          <aside class="knowledge-sidebar"><div class="panel-caption">我的知识库 <span>{{ knowledgeBases.length }}</span></div><button v-for="base in knowledgeBases" :key="base.id" class="knowledge-item" :class="{ selected: selectedKnowledgeBaseId === base.id }" @click="selectedKnowledgeBaseId = base.id; loadDocuments()"><strong>{{ base.name }}</strong><small>{{ base.description || '暂无描述' }}</small></button><div v-if="!knowledgeBases.length" class="empty-hint">还没有知识库，先创建一个吧。</div></aside>
          <div class="knowledge-content"><template v-if="selectedKnowledgeBaseId"><div class="document-toolbar"><div><h2>{{ knowledgeBases.find(item => item.id === selectedKnowledgeBaseId)?.name }}</h2><p>{{ documents.length }} 份文档</p></div><div class="document-actions"><button class="secondary-action" type="button" @click="refreshDocuments">刷新状态</button><label class="upload-action">{{ knowledgeBusy ? '处理中…' : '上传文档' }}<input id="knowledge-file" type="file" accept=".pdf,.docx,.txt,.md" :disabled="knowledgeBusy" @change="uploadFile = $event.target.files?.[0] || null; uploadFile && uploadDocument()" /></label></div></div><div v-if="documents.length" class="document-list"><article v-for="doc in documents" :key="doc.id" class="document-row"><div class="file-mark">▤</div><div class="document-info"><strong>{{ doc.title }}</strong><small>最新版本 {{ doc.latestVersion || 1 }} · 更新于 {{ new Date(doc.updatedAt).toLocaleDateString('zh-CN') }}</small><small>{{ doc.publishedVersion ? `当前发布：版本 ${doc.publishedVersion}` : '尚未发布，用户暂不可检索' }}</small><small v-if="doc.lastError" class="document-error">{{ doc.lastError }}</small></div><button v-if="doc.jobStatus === 'FAILED' && doc.latestJobId" class="secondary-action publish-action" :disabled="knowledgeBusy" @click="retryIngestion(doc)">重新入库</button><span class="job-status" :class="documentStatusClass(doc)" :title="doc.lastError || ''">{{ documentStatusLabel(doc) }}</span><button v-if="doc.versionStatus === 'READY' && doc.latestVersion !== doc.publishedVersion" class="secondary-action publish-action" :disabled="knowledgeBusy" @click="publishDocumentVersion(doc)">发布版本</button></article></div><div v-else class="knowledge-empty"><div class="empty-symbol">▤</div><strong>还没有文档</strong><span>上传 PDF、DOCX、TXT 或 Markdown 文件开始入库</span><label class="secondary-action">选择文件<input type="file" accept=".pdf,.docx,.txt,.md" :disabled="knowledgeBusy" @change="uploadFile = $event.target.files?.[0] || null; uploadFile && uploadDocument()" /></label></div></template><div v-else class="knowledge-empty"><strong>选择一个知识库</strong><span>或先创建新的知识库</span></div></div>
        </div>
      </section>
    </template>
    <template v-else-if="view === 'chat'">
    <div class="chat-layout">
    <aside class="history-sidebar" :class="{ open: historyOpen }">
      <div class="history-brand"><span class="brand-mark">C</span><span>企业服务助手</span></div>
      <button class="sidebar-new-chat" type="button" :disabled="busy" @click="createSession"><span>＋</span> 开启新对话</button>
      <div class="history-caption">历史会话 <span>{{ sessions.length }}</span></div>
      <nav class="history-list" aria-label="历史会话">
        <button v-for="session in sessions" :key="session.id" type="button" class="history-entry" :class="{ active: currentId === session.id }" :title="session.title || '新对话'" :disabled="busy" @click="openSession(session.id)">
          <span class="history-entry-title">{{ session.title || '新对话' }}</span>
          <small>{{ sessionUpdatedLabel(session) }}</small>
        </button>
        <div v-if="!sessions.length" class="history-empty">还没有历史会话</div>
      </nav>
      <div class="history-sidebar-footer">
        <button v-if="userRole === 'ADMIN'" type="button" :disabled="busy" @click="setView('access'); historyOpen = false">组织与权限</button>
        <button v-if="diagnosticsEnabled && userRole === 'ADMIN'" type="button" :disabled="busy" @click="setView('diagnostics'); historyOpen = false">异常管理</button>
        <button v-if="userRole === 'ADMIN'" type="button" :disabled="busy" @click="setView('knowledge'); historyOpen = false">知识库管理</button>
        <button type="button" :disabled="busy" @click="logout()">退出登录</button>
      </div>
    </aside>
    <button v-if="historyOpen" class="sidebar-backdrop" aria-label="关闭历史会话" @click="historyOpen = false"></button>
    <section class="chat-main">
    <header class="topbar">
      <div class="conversation-name">
        <button class="history-toggle" type="button" aria-label="打开历史会话" @click="historyOpen = !historyOpen">☰</button>
        <span class="brand-mark">C</span>
        <span>{{ currentSession?.title || '新对话' }}</span>
        <span class="separator"></span>
        <span class="assistant-label"><i></i> 专属服务</span>
      </div>
      <div class="topbar-actions">
        <HandoffPanel v-if="currentId" :key="'hof-'+currentId" ref="handoff" :session="currentId" :api="api"
          @available="canTransfer=$event" @navigate="openSession" />
        <Aftercare @denied="choice=null" ref="aftercare" :can-transfer="canTransfer" @transfer="handoff?.open('AFTERCARE',$event)" v-if="currentId" :key="currentId" :session="currentId" :api="api" />
        <span class="service-status"><i></i> 服务在线</span>
        <button class="new-conversation mobile-new-chat" type="button" :disabled="busy" @click="createSession"><span>＋</span> 新对话</button>
      </div>
    </header>

    <section class="conversation" ref="messagesEl" @scroll.passive="onScroll">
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
          <div class="message-body" :class="{ 'order-text': message.role === 'assistant' && message.content?.startsWith('【模拟订单】') }">{{ message.content }}</div>
          <div v-if="canCopy(message)" class="copy-action">
            <button type="button" @click="copyAnswer(message.id)">复制正文</button>
            <span role="status">{{ feedback?.id === message.id ? feedback.text : '' }}</span>
          </div>
          <template v-if="message.id===currentSession.messages.at(-1)?.id && currentSession.suggestion">
            <button v-if="currentSession.suggestion==='PROGRESS'" class="transfer-link" @click="aftercare?.open()">查看原售后进度</button>
            <button v-else-if="canTransfer" class="transfer-link" @click="handoff?.open(currentSession.suggestion)">核对人工交接内容</button>
          </template>
          <OrderChoice v-if="choice && choice.id === message.id" :choice="choice"
            @pick="aftercare?.open($event)" @manual="aftercare?.open()" />
          <div v-if="message.role === 'assistant' && message.citations?.length" class="message-citations">
            <div class="citation-heading">参考资料</div>
            <div v-for="(citation, index) in message.citations" :key="`${citation.documentId}-${citation.chunkIndex}`" class="citation-item">
              <strong>[{{ citation.sourceNumber ?? index + 1 }}] {{ citation.documentTitle }}</strong>
              <span v-if="citation.sectionPath">{{ citation.sectionPath }}</span>
              <span v-if="citation.locationStatus === 'EXACT'">版本 {{ citation.documentVersionId }} · 片段 {{ citation.chunkIndex + 1 }}</span>
              <span v-else-if="citation.locationStatus === 'UNAVAILABLE'">原片段已不可定位</span>
              <span v-else>历史摘录 · 原版本未知</span>
              <small>{{ citation.excerpt }}</small>
            </div>
          </div>
          <small v-if="message.unverifiedCitation" class="answer-failure">部分引用无法核实，请核对资料原文。</small>
          <div v-if="message.failureCode" class="answer-failure">
            {{ message.failureCode === 'CHAT_CANCELLED' ? '回答已中止' : '回答失败' }}
            <button type="button" :disabled="busy || !!draft" @click="draft = message.content; error = ''">重新编辑</button>
          </div>
        </article>
        <article v-if="busy && !streamingResponse" class="message-row assistant">
          <div class="message-author">客服助手</div>
          <div class="typing"><i></i><i></i><i></i></div>
        </article>
      </div>
    </section>

    <footer class="composer-area">
      <div v-if="busy || !following" class="reading-bar">
        <span role="status">{{ busy ? (streamingResponse ? '正在生成' : '正在等待回答') : '' }}</span>
        <button v-if="!following" type="button" @click="latest">回到最新 ↓</button>
      </div>
      <button v-if="transferFailure && error && canTransfer" class="transfer-link" @click="handoff?.open('DEPENDENCY')">请人工核实服务异常</button>
      <div v-if="error" class="error-message" role="alert">{{ error }}</div>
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
          <button v-if="busy" class="send-button" type="button" aria-label="停止生成" title="停止生成" @click="stopStream">■</button>
          <button v-else class="send-button" type="submit" :disabled="!canSend" aria-label="发送消息">↑</button>
        </div>
      </form>
      <p class="disclaimer"><span>✦</span> 智能助手生成的回答仅供参考，重要事项请以正式确认为准</p>
    </footer>
    </section>
    </div>
    </template>
  </main>
</template>
