<script setup>
import { ref, onMounted, onUnmounted } from 'vue'

const props = defineProps({ api: Function })
const data = ref(null), loading = ref(false), error = ref('')
const limit = ref(20)
let revision = 0

async function refresh() {
  const request = ++revision
  loading.value = true
  data.value = null
  limit.value = 20
  error.value = ''
  try {
    const snapshot = await props.api('/api/admin/diagnostics/rag')
    if (request === revision) data.value = snapshot
  } catch (e) {
    if (request !== revision) return
    error.value = ({
      403:'当前账号没有查看权限。',
      404:'当前服务未启用 AI 问答观测。'
    })[e.status] || '暂时无法读取问答记录，请稍后刷新。'
  } finally {
    if (request === revision) loading.value = false
  }
}
onMounted(refresh)
onUnmounted(() => revision++)

const paths = {generation:'模型生成', clarify:'需澄清', exact_cache:'精确缓存', similar_cache:'相似缓存',
  insufficient:'证据不足', no_evidence:'无证据', pending:'处理未完成'}
const modes = {vector:'向量检索',hybrid:'混合检索',ranked:'混合检索与重排'}
const results = {success:'成功',failed:'失败',cancelled:'已取消',timeout:'超时',connect:'连接失败',
  http_502:'HTTP 502',http_503:'HTTP 503',http_504:'HTTP 504'}
const stages = {cacheMs:'缓存查找',embedMs:'向量化',retrieveMs:'检索',selectMs:'筛选',generateMs:'生成'}
const counts = {vectorN:'向量召回',lexicalN:'关键词召回',fusedN:'融合去重',rankedN:'重排后',sentN:'送入模型'}
const format = new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',dateStyle:'short',timeStyle:'medium',hour12:false})
const ms = n => n == null ? '—' : n+' ms'
function usage({known,missing}) {
  if (!missing) return known ?? '未调用'
  return (known == null ? '未知' : '已知 '+known)+'（缺 '+missing+' 次）'
}
function tokens(attempts,key) {
  if (!attempts.length) return '未调用'
  const values = attempts.map(a=>a[key]).filter(n=>n!=null)
  if (!values.length) return '未知'
  return (values.length<attempts.length?'已知 ':'')+values.reduce((a,b)=>a+b,0)
}
function cache(item) {
  if (item.cacheError) return '查找异常'
  if (item.cacheMs == null) return '未查找'
  return item.path.endsWith('_cache') ? paths[item.path]+'命中' : '未命中'
}
</script>

<template>
  <section class="observations" aria-label="AI 问答观测">
    <header>
      <div><h1>AI 问答</h1><p>本租户最近写入的 100 条知识问答 · 北京时间 · 展开查看详情</p></div>
      <button :disabled="loading" @click="refresh">刷新</button>
    </header>
    <p v-if="loading" role="status">正在读取记录…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="data">
      <div class="totals">
        <div>问答次数<strong>{{ data.summary.requests }}</strong></div>
        <div>平均耗时<strong>{{ ms(data.summary.averageMs) }}</strong></div>
        <div>缓存命中<strong>{{ data.summary.exactHits + data.summary.similarHits }}</strong>
          <small>精确 {{ data.summary.exactHits }} · 相似 {{ data.summary.similarHits }}</small></div>
        <div>模型调用<strong>{{ data.summary.calls }}</strong></div>
        <div>输入 Token<strong>{{ usage(data.summary.input) }}</strong></div>
        <div>输出 Token<strong>{{ usage(data.summary.output) }}</strong></div>
      </div>
      <p v-if="!data.items.length" role="status">暂无记录。完成一次知识问答后，请刷新查看。</p>
      <template v-else>
        <div class="grid columns"><span>完成时间</span><span>路径</span><span>结果</span><span>总耗时</span><span>输入 / 输出 Token</span></div>
        <details v-for="row in data.items.slice(0,limit)" :key="row.observationId">
          <summary class="grid">
            <time>{{ format.format(new Date(row.finishedAt)) }}</time>
            <span>{{ paths[row.path] }}</span>
            <span :class="{warn:row.outcome!=='success'}">{{ results[row.outcome] }}</span>
            <span>{{ ms(row.totalMs) }}</span>
            <span>{{ row.attempts.length ? tokens(row.attempts,'inputTokens')+' / '+tokens(row.attempts,'outputTokens') : '未调用' }}</span>
          </summary>
          <div class="detail">
            <p>{{ modes[row.mode] }} · 缓存{{ cache(row) }}</p>
            <p class="warn" v-if="row.lexicalTimeout || row.revisionChanged || row.rankTimeout">
              {{ [row.lexicalTimeout && '关键词超时，回退向量检索',row.revisionChanged && '资料版本变化',row.rankTimeout && '重排超时'].filter(Boolean).join(' · ') }}
            </p>
            <h2>候选数量</h2>
            <dl><div v-for="(label,key) in counts" :key="key"><dt>{{ label }}</dt><dd>{{ row[key] ?? '—' }}</dd></div></dl>
            <h2>阶段耗时</h2>
            <dl><div v-for="(label,key) in stages" :key="key"><dt>{{ label }}</dt><dd>{{ ms(row[key]) }}</dd></div></dl>
            <h2>模型调用</h2>
            <p v-if="!row.attempts.length">未调用生成模型</p>
            <div class="attempt" v-for="a in row.attempts" :key="a.ordinal">
              <b>{{ a.role==='primary'?'主模型':'备用模型' }} · {{ results[a.outcome] }}</b>
              <span>耗时 {{ ms(a.elapsedMs) }}</span><span>首段 {{ ms(a.firstMs) }}</span>
              <span>输入 {{ a.inputTokens ?? '未知' }}</span><span>输出 {{ a.outputTokens ?? '未知' }}</span>
            </div>
            <small>— 表示未执行或无可用数据。首段等待已计入生成耗时。用量仅统计模型返回值。</small>
            <small>记录编号 {{ row.observationId }}</small>
          </div>
        </details>
        <button v-if="limit<data.items.length" class="more" @click="limit+=20">加载更多（{{ limit }} / {{ data.items.length }}）</button>
      </template>
    </template>
  </section>
</template>

<style scoped>
.observations { font-variant-numeric:tabular-nums; padding-bottom:24px }
header { display:flex; align-items:center; justify-content:space-between; gap:14px }
h1 { margin:0; font-size:24px }
h2 { margin:18px 0 8px; font-size:14px }
p,small,dt,.columns,.totals { color:#52675c }
p { margin:6px 0 10px }
small { display:block; margin-top:6px; overflow-wrap:anywhere }
button { background:var(--forest); color:white; border-radius:9px; padding:10px 16px; cursor:pointer; flex:none }
button:disabled { opacity:.55 }
.more { display:block; margin:16px auto }
.totals,dl { display:grid; gap:10px; margin:16px 0; grid-template-columns:repeat(auto-fit,minmax(150px,1fr)) }
.totals div,details { border:1px solid #dce5de; background:white; border-radius:12px }
.totals div { padding:14px }
strong { display:block; font-size:18px; color:var(--forest-dark); margin-top:8px; overflow-wrap:anywhere }
.grid,.attempt { display:grid; grid-template-columns:1.45fr 1fr .7fr .9fr 1.3fr 14px; gap:8px; padding:12px 16px; align-items:center }
.columns,dt { font-size:12px }
details { margin-bottom:7px; overflow:hidden }
summary { cursor:pointer; list-style:none }
summary::after { content:'＋'; color:var(--forest) }
[open] summary::after { content:'−' }
summary:hover,[open] summary { background:#edf5f0 }
summary:focus-visible { outline:2px solid var(--forest); outline-offset:-3px }
.detail { padding:10px 16px 16px }
dl { margin:0; background:#f5f8f6; padding:12px; border-radius:9px }
dd { margin:4px 0 0; font-weight:600 }
.attempt { padding:9px 0; border-top:1px solid var(--line); font-size:13px }
.warn,[role=alert] { color:#98411d }
@media(max-width:760px){
  .columns { display:none }
  summary.grid,.attempt { grid-template-columns:1fr 1fr; font-size:13px; overflow-wrap:anywhere }
  summary span:last-child::before { content:'输入 / 输出 Token ' }
  summary::after { text-align:right }
  dl,.totals { grid-template-columns:1fr 1fr }
}
</style>
