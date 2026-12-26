<script setup>
import { onMounted, onUnmounted, reactive, ref } from 'vue'

import RagObservations from './RagObservations.vue'
const showRag = ref(false)
const props = defineProps({ api: Function })
defineEmits(['back','logout'])
const fields = { from:'开始时间',to:'结束时间',userId:'用户 ID',code:'错误码',source:'来源',traceId:'追踪号',jobId:'任务 ID' }
const labels = { occurrenceId:'事件 ID',occurredAt:'发生时间',level:'级别',stage:'阶段',source:'来源',code:'错误码',
  summary:'说明',retryable:'可重试',traceId:'追踪号',userId:'用户 ID',sessionId:'会话 ID',jobId:'任务 ID',
  parentJobId:'原任务 ID',eventId:'投递事件 ID',attempt:'尝试次数' }
const filters = reactive({})
const items = ref([]), alerts = ref([]), summary = ref(null), detail = ref(null)
const alertError = ref('')
const error = ref(''), busy = ref(false), notice = ref(''), cursor = ref(null)
const seen = new Set()
let alertGeneration = 0
let generation = 0, selection = 0, timer, applied = ''
const get = path => props.api('/api/admin/diagnostics/' + path)
const time = value => new Date(value).toLocaleString('zh-CN',{hour12:false})
function reset() {
  for (const key of Object.keys(fields)) filters[key] = ''
  search()
}
async function search(more=false) {
  const current = ++generation
  selection++
  detail.value = null
  error.value = ''
  busy.value = true
  try {
    if (!more) {
      const params = new URLSearchParams()
      for (const [key,value] of Object.entries(filters)) {
        if (value) params.set(key,['from','to'].includes(key) ? new Date(value).toISOString() : value.trim())
      }
      applied = params.toString()
      items.value = []
      summary.value = cursor.value = null
    }
    const suffix = more ? '&cursor='+encodeURIComponent(cursor.value) : ''
    const [events,stats] = await Promise.all([get('events?'+applied+suffix),get('summary?'+applied)])
    if (generation !== current) return
    items.value = more ? items.value.concat(events.items) : events.items
    cursor.value = events.nextCursor
    summary.value = stats
  } catch (e) {
    if (generation === current) error.value = e.message
  } finally {
    if (generation === current) busy.value = false
  }
}
async function inspect(id) {
  const current = ++selection
  error.value = ''
  try {
    const row = await get('events/'+id)
    if (current === selection) detail.value = row
  } catch (e) {
    if (current === selection) error.value = e.message
  }
}
function related(id) {
  for (const key of Object.keys(fields)) filters[key] = ''
  filters.jobId = id
  search()
}
async function refreshAlerts() {
  const current = ++alertGeneration
  try {
    const result = []
    let next
    do {
      const page = await get('alerts'+(next ? '?cursor='+encodeURIComponent(next) : ''))
      result.push(...page.items)
      next = page.nextCursor
    } while (next)
    if (alertGeneration !== current) return
    alertError.value = ''
    alerts.value = result
    const fresh = result.filter(item => !seen.has(item.id))
    notice.value = fresh.length ? '新增 '+fresh.length+' 条告警' : ''
    fresh.forEach(item => seen.add(item.id))
  } catch { if (alertGeneration === current) alertError.value = '无法刷新告警，请稍后重试' }
}
onMounted(() => {
  search()
  refreshAlerts()
  timer = setInterval(refreshAlerts,60000)
})
onUnmounted(() => { generation++; selection++; alertGeneration++; clearInterval(timer) })
</script>

<template>
  <header class="topbar">
    <strong>异常管理</strong>
    <div class="topbar-actions"><button @click="$emit('back')">客服问答</button><button @click="$emit('logout')">退出登录</button></div>
  </header>
  <section class="diagnostics">
    <nav aria-label="诊断视图">
      <button :aria-pressed="!showRag" @click="showRag=false">服务异常</button>
      <button :aria-pressed="showRag" @click="showRag=true">AI 问答</button>
    </nav>
    <RagObservations v-if="showRag" :api="api" />
    <template v-else>
    <div class="heading"><h1>服务异常</h1><button @click="refreshAlerts(); search()">刷新</button></div>
    <article>
      <strong v-if="alertError" class="warning">{{ alertError }}</strong>
      <strong v-else>活动告警 · {{ alerts.length }}</strong> <span role="status">{{ notice }}</span>
      <p v-for="a in alertError ? [] : alerts" :key="a.id" class="warning">{{ a.source }} · {{ a.code }}　近 5 分钟 {{ a.windowCount }} 次　{{ time(a.openedAt) }} 触发</p>
    </article>
    <form @submit.prevent="search()">
      <label v-for="(label,key) in fields" :key="key">{{ label }}
        <input v-model="filters[key]" :type="['from','to'].includes(key) ? 'datetime-local':'text'" :placeholder="label" />
      </label>
      <div><button class="primary" :disabled="busy">查询</button> <button type="button" @click="reset">重置</button></div>
    </form>
    <p v-if="error" role="alert" class="warning">{{ error }} <button @click="search()">重试</button></p>
    <article v-if="summary">
      <strong>事件 {{ summary.total }} 条（不含恢复）</strong>
      <span :class="{warning:summary.coverage!=='OK'}">　{{ {OK:'采集正常',UNKNOWN:'部分时段采集状态未知',PARTIAL:'存在采集缺口'}[summary.coverage] }}</span>
      <p>默认最近 24 小时 · 最多查询 30 天 · 更新于 {{ time(summary.asOf) }}</p>
      <div class="counts"><span v-for="c in summary.counts" :key="c.source+c.code+c.level">{{ c.source }} / {{ c.code }} · {{ c.level }} × {{ c.n }}</span></div>
    </article>
    <p v-if="busy">正在查询…</p>
    <p v-else-if="!error && !items.length">此条件下没有事件记录</p>
    <div class="results">
      <section>
        <button v-for="e in items" :key="e.occurrenceId" class="row" :class="{selected:detail?.occurrenceId===e.occurrenceId}" @click="inspect(e.occurrenceId)">
          <small>{{ time(e.occurredAt) }} · {{ e.source }} / {{ e.stage }}</small>
          <strong :class="{warning:e.level==='ERROR'}">{{ e.level }}　{{ e.code }}</strong>
          <span>{{ e.summary }}</span>
        </button>
        <button v-if="cursor" :disabled="busy" @click="search(true)">加载更多</button>
      </section>
      <article v-if="detail" class="detail">
        <div class="heading"><strong>事件详情</strong><button @click="detail=null">关闭</button></div>
        <dl><template v-for="(label,key) in labels" :key="key">
          <dt>{{ label }}</dt><dd>{{ key==='occurredAt' ? time(detail[key]) : key==='retryable' ? (detail[key]?'是':'否') : detail[key] ?? '—' }}</dd>
        </template></dl>
        <button v-if="detail.jobId" @click="related(detail.jobId)">查看任务历史</button>
        <button v-if="detail.parentJobId" @click="related(detail.parentJobId)">查看原任务</button>
      </article>
    </div>
    </template>
  </section>
</template>

<style scoped>
.diagnostics {width:min(1150px,100%);margin:auto;padding:24px;overflow:auto; font-size:14px}
nav { display:flex; gap:6px; margin-bottom:16px }
nav [aria-pressed=true] { color:white; background:var(--forest) }
.heading {display:flex;align-items:center;justify-content:space-between}
article,form,.row {background:white;border:1px solid var(--line);border-radius:14px;padding:18px;margin-bottom:12px}
form,.results,dl {display:grid;gap:12px;align-items:end}
form {grid-template-columns:repeat(auto-fit,minmax(210px,1fr))}
input {display:block;box-sizing:border-box;width:100%;margin-top:6px;padding:9px;border:1px solid #cdd7d0;border-radius:6px}
button {background:var(--sage);color:var(--forest);padding:9px 14px;border-radius:9px;cursor:pointer}
button:hover,.selected {background:#dcebe2}
.primary {background:var(--forest);color:white}
.results {grid-template-columns:minmax(0,1fr) minmax(0,1fr);align-items:start}
.row {display:grid;gap:6px;text-align:left;width:100%;overflow-wrap:anywhere}
.detail {position:sticky;top:0}
dl {grid-template-columns:90px 1fr;align-items:start}
dd {margin:0;overflow-wrap:anywhere}
dt,small,p {color:#57695f}
.warning {color:#a13219}
.counts {display:flex;gap:8px;flex-wrap:wrap}
.counts span {background:#f2f6ef;padding:6px;border-radius:5px;overflow-wrap:anywhere}
@media(max-width:760px){.results{display:flex;flex-direction:column-reverse}.results>*{width:100%}.detail{position:static}.diagnostics{padding:14px}}
</style>
