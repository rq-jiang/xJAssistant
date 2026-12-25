<script setup>
import { computed, onMounted, ref } from 'vue'

const props = defineProps({ api: Function, session: String })
const emit = defineEmits(['available','navigate'])
const base = '/api/sessions/' + props.session
const path = base + '/handoffs'
const modal = ref(), info = ref({records:[]}), applications = ref([])
const category = ref('GENERAL'), selected = ref(''), share = ref(false)
const draft = ref(null), busy = ref(false), notice = ref(''), foreign = ref(null)
const categories = { GENERAL:'请求人工协助', AFTERCARE:'核对售后申请', EVIDENCE:'政策依据不足', DEPENDENCY:'服务暂时不可用' }
const labels = { UNKNOWN:'工单待核实', ACCEPTED:'工单已受理，等待人工接手', TAKEN:'模拟客服已接手',
  RESOLVED:'工单已解决', REJECTED:'未受理，未创建工单' }
const original = { UNKNOWN:'待核实', ACCEPTED:'等待审核', REJECTED:'未受理', APPROVED:'审核通过', DENIED:'审核拒绝' }
const linked = computed(() => category.value === 'AFTERCARE')
const source = id => applications.value.find(a => a.id === id)
const time = ms => new Date(ms).toLocaleString('zh-CN',{ timeZone:'Asia/Shanghai',hour12:false })
const post = (op,data) => props.api(path+'/'+op,{method:'POST',body:JSON.stringify(data)})
async function load(){
  info.value = await props.api(path)
  emit('available',!!info.value.enabled)
}
onMounted(() => load().catch(() => {}))
async function run(fn){
  if (busy.value) return
  busy.value = true
  notice.value = ''
  try { await fn() }
  catch(e){
    if (e.status === 403) {
      info.value = {records:[]}
      applications.value = []
      draft.value = null
      foreign.value = null
      emit('available',false)
      notice.value = '当前无权查看或办理此工单。'
    } else {
      notice.value = [notice.value || e.message, '列表未刷新，请核对原工单，勿重复提交。'].filter(Boolean).join(' ')
    }
  }
  finally { busy.value = false }
}
async function refresh(){
  await load()
  const aft = await props.api(base+'/aftercare').catch(() => null)
  applications.value = aft?.records || []
}
function open(reason='GENERAL',id=''){
  if (busy.value) return
  category.value = reason
  selected.value = id
  share.value = false
  foreign.value = null
  modal.value.showModal()
  run(async () => {
    await refresh()
    if (linked.value && !id && applications.value.length===1) selected.value=applications.value[0].id
  })
}
function prepare(){
  run(async () => {
    const result = await post('preview',{category:category.value,shareRef:linked.value && share.value,
      ...(linked.value ? {aftercareId:selected.value} : {})})
    if (result.state==='DRAFT') draft.value=result
    else {
      notice.value='同一事项已有工单，请查看原进度。'
      if (result.sessionId !== props.session) foreign.value=result.sessionId
      await load()
    }
  })
}
function decide(op){
  run(async () => {
    const {id:previewId,version}=draft.value
    try {
      const result=await post(op,{previewId,version})
      notice.value=result.state==='CANCELLED'?'已取消预览，未提交工单。':labels[result.state]
      if (result.sessionId !== props.session) foreign.value=result.sessionId
    } catch(e) {
      if (e.status === 403) throw e
      notice.value=op==='confirm'?'未能核实提交结果，请先刷新工单列表，勿重复提交。':e.message
    } finally { draft.value=null }
    await refresh()
  })
}
function lookup(record){
  run(async () => {
    const current=await post('status',{id:record.id})
    await refresh()
    if (current.stale) notice.value='本次未取得可信的新回执，保留上次状态。请稍后再查。'
  })
}
defineExpose({open})
</script>

<template>
  <button v-if="info.enabled" class="entry" @click="open()">人工工单</button>
  <dialog class="service-panel" ref="modal" aria-label="模拟人工客服" @cancel="(draft || busy) && $event.preventDefault()">
    <header><strong>模拟人工客服</strong><button v-if="!draft" :disabled="busy" @click="modal.close()">关闭</button></header>
    <p>仅本机模拟 · 无真人在线聊天</p>
    <p v-if="busy" role="status">正在处理，请稍候…</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <fieldset :disabled="busy">
      <section v-if="draft">
        <h3>核对移交清单</h3>
        <p>接收方为本机模拟工单服务，用于核实本次问题。</p>
        <div class="summary">
          <b>{{ categories[draft.category] }}</b>
          <p>{{ draft.summary }}</p>
          <p>{{ draft.sharedTrace ? '附带原申请查询引用，追踪号 '+draft.sharedTrace : '不附带原申请查询引用' }}</p>
          <small>另发送隔离客户别名、随机请求号和模板版本。不会发送聊天记录、资料原文或完整订单号。</small>
        </div>
        <p>双方确认终态后保留 7 天，未核实前保留。<br>本次授权有效至 {{ time(draft.expires) }}（北京时间）</p>
        <button @click="decide('cancel')">取消或修改</button>
        <button class="primary" @click="decide('confirm')">同意并提交工单</button>
      </section>
      <template v-else>
        <button v-if="foreign" @click="modal.close(); emit('navigate',foreign)">前往原会话</button>
        <form v-if="info.write" @submit.prevent="prepare">
          <label>需要什么帮助？
            <select v-model="category" @change="share=false; selected=''">
              <option v-for="(label,key) in categories" :key="key" :value="key">{{ label }}</option>
            </select>
          </label>
          <template v-if="linked">
            <label>本会话的售后申请
              <select v-model="selected" required @change="share=false">
                <option disabled value="">请选择本人申请</option>
                <option v-for="a in applications" :key="a.id" :value="a.id">{{ a.product }} · 尾号 {{ a.suffix }} · {{ a.trace }} · {{ original[a.state] }}</option>
              </select>
            </label>
            <p v-if="!applications.length">暂无可关联申请，请返回原会话或选择普通人工协助。</p>
            <label class="check"><input v-model="share" type="checkbox"> 附带原申请查询引用</label>
            <p>不勾选时，客服无法直接查询原申请。移交后，同商品暂停重复办理，原进度仍可查。</p>
          </template>
          <button class="primary" :disabled="linked && !source(selected)">预览移交内容</button>
        </form>
        <p v-else>创建已关闭，仍可查看原工单。</p>
        <header><h3>本会话工单</h3><button @click="run(refresh)">刷新列表</button></header>
        <small>刷新只重读工单记录，点击“查询工单进度”核实最新回执。</small>
        <p v-if="!info.records.length">暂无已提交的工单。</p>
        <article v-for="r in info.records" :key="r.id">
          <b class="record-state">{{ labels[r.state] || '状态暂不可用，请刷新列表' }}</b>
          <p>{{ r.summary }}</p>
          <p v-if="r.aftercareId">原售后状态 · {{ original[source(r.aftercareId)?.state] || '请在售后页核实' }}<br>工单解决不表示审核通过或退款到账。</p>
          <p v-if="r.state==='UNKNOWN'">请勿重提。{{ r.manual ? '超过 24 小时，请凭追踪号联系演示维护人。' : '可按原请求查询。' }}</p>
          <small><span v-if="r.trace">追踪号 {{ r.trace }}</span><span v-if="r.ticket"> · 工单号 {{ r.ticket }}</span></small>
          <small v-if="r.checkedAt">最近核实 {{ time(r.checkedAt) }}（北京时间）</small>
          <button v-if="['ACCEPTED','TAKEN','UNKNOWN'].includes(r.state)" @click="lookup(r)">查询工单进度</button>
        </article>
      </template>
    </fieldset>
  </dialog>
</template>

<style scoped>
dialog { margin:auto; width:min(460px,94vw); max-height:86dvh; padding:24px; border:none; border-radius:18px; color:#193e37 }
dialog::backdrop { background:#10263766 }
header { display:flex; align-items:center; justify-content:space-between; gap:10px }
strong { font-size:19px }
fieldset { padding:0; border:none; min-width:0 }
label { display:grid; gap:6px; margin:12px 0 }
.check { display:flex; align-items:center }
button,select { padding:9px 12px; border:1px solid #cadbd6; border-radius:8px; background:white; color:#194b42; font-size:14px; max-width:100% }
button { cursor:pointer }
button:disabled { opacity:.5 }
.primary { background:#126354; color:white }
button + button { margin-left:6px }
h3 { font-size:16px; margin:18px 0 }
p,small { line-height:1.6; color:#486960; font-size:14px }
p { margin:10px 0 }
small { font-size:12px; display:block }
.summary,article { background:#f0f7f3; border-radius:12px; padding:14px; margin:10px 0 }
article button { margin-top:10px }
.entry { white-space:nowrap }
[role=status] { color:#905021 }
@media(max-width:520px) { .entry { padding:7px; font-size:12px } }
</style>
