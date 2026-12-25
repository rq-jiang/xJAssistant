<script setup>
import { computed, onMounted, ref } from 'vue'
import { unavailable, recheck, beijing as time } from './presentation.js'
const props = defineProps({ session: String, api: Function, canTransfer: Boolean })
const emit = defineEmits(['transfer', 'denied'])
const base = '/api/sessions/' + props.session + '/aftercare'
const modal = ref(null), info = ref({}), items = ref([]), preview = ref(null)
const selection = ref(''), quantity = ref(1), reason = ref(''), error = ref(''), busy = ref(false)
const item = computed(() => items.value[selection.value])
const types = { RETURN:'退货', EXCHANGE:'同款换货' }
const reasons = { SIZE:'尺码不合适', QUALITY:'商品质量问题' }
const states = { ACCEPTED:'已受理，等待审核', REJECTED:'申请被拒绝，未建单，请重新核验资格',
  UNKNOWN:'待核实，请勿重复提交。可凭追踪号联系人工客服核对。', APPROVED:'审核通过', DENIED:'审核拒绝' }
const post = (path,data) => props.api(base+'/'+path,{method:'POST',body:JSON.stringify(data)})
let loadId = 0
async function load(){
  const current = ++loadId
  const data = await props.api(base)
  if (current === loadId) info.value = data
}
onMounted(() => load().catch(() => {}))
async function run(fn){
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await fn() }
  catch (e) {
    if (e.status === 403) {
      info.value = {}
      items.value = []
      preview.value = null
      selection.value = ''
      emit('denied')
      error.value = '当前无权查看或办理此项售后。'
    } else {
      error.value = e.message?.includes('工单保护') ? e.message : '暂时无法核实，列表可能未更新。请刷新列表核对原申请，勿重复提交。'
    }
  }
  finally { busy.value = false }
}
async function refresh(){
  const previous = item.value
  selection.value = ''
  items.value = []
  await load()
  if (!info.value.write || !info.value.enabled) {
    emit('denied')
    return
  }
  items.value = await props.api(base+'/items')
  if (previous) selectFresh(previous)
}
function selectFresh(row) {
  const index = recheck(items.value, row)
  if (index < 0) error.value = '订单信息已变化，请重新选择。'
  else selection.value = index
}
function open(row){
  if (busy.value) return
  modal.value.showModal()
  run(async () => {
    selection.value = ''
    reason.value = ''
    quantity.value = 1
    await refresh()
    if (row && info.value.enabled && info.value.write) selectFresh(row)
  })
}
defineExpose({ open })
function prepare(){
  if (!item.value || unavailable(item.value)) {
    error.value = '商品资格已变化，请刷新列表重新核对。'
    return
  }
  const { line,kind } = item.value
  run(async () => {
    preview.value = await post('preview',{line,kind,quantity:quantity.value,reason:reason.value})
  })
}
function act(op,d){
  run(async () => {
    let result
    try { result = await post(op,{id:d.id,version:d.version}) }
    catch (e) {
      if (op==='confirm') {
        preview.value = null
        selection.value = ''
        if (e.status !== 403) await load()
      }
      throw e
    }
    preview.value = null
    if (result.state==='INVALID') error.value='预览已失效，请重新核验。'
    if (op==='confirm') selection.value=''
    await refresh()
  })
}
</script>
<template>
  <button v-if="info.enabled" type="button" class="aft-open" @click="open()">模拟售后</button>
  <dialog class="service-panel" ref="modal" aria-label="模拟退换货" @cancel="(preview || busy) && $event.preventDefault()">
    <header><strong>模拟退换货</strong><button v-if="!preview" :disabled="busy" @click="modal.close()">关闭</button></header>
    <p>仅处理合成订单 · 时间为北京时间</p>
    <p v-if="busy" role="status">正在处理，请稍候…</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <fieldset :disabled="busy">
      <section v-if="preview">
        <h3>请核对申请</h3>
        <b>尾号 {{ preview.suffix }} · {{ preview.product }}</b>
        <p>{{ types[preview.kind] }} × {{ preview.quantity }} · {{ reasons[preview.reason] }}</p>
        <p>资格截止 {{ time(preview.deadline) }}<br>预览到期 {{ time(preview.expires) }}</p>
        <p>确认只提交申请，结果以审核为准。</p>
        <button @click="act('cancel',preview)">取消并修改</button>
        <button class="primary" @click="act('confirm',preview)">确认提交申请</button>
      </section>
      <template v-else>
        <form v-if="info.enabled && info.write" @submit.prevent="prepare">
          <label>订单商品与类型
            <select v-model="selection" required>
              <option value="" disabled>请选择本人订单</option>
              <option v-for="(row,index) in items" :key="row.line+row.kind" :value="index">
                尾号 {{ row.suffix }} · {{ row.product }} · {{ types[row.kind] }}
              </option>
            </select>
          </label>
          <template v-if="item">
            <p>已占用 {{ item.occupied }} 件 · 可申请 {{ item.available }} 件<br>资格截止 {{ time(item.deadline) }}</p>
            <p v-if="unavailable(item)">
              {{ unavailable(item) }}，请核对已有申请或联系人工客服。
            </p>
            <template v-else>
              <label>数量<input v-model.number="quantity" type="number" min="1" :max="item.available" required></label>
              <label>原因<select v-model="reason" required><option value="" disabled>请选择原因</option>
                <option v-for="(label,key) in reasons" :key="key" :value="key">{{ label }}</option>
              </select></label>
              <button class="primary">生成预览</button>
            </template>
          </template>
        </form>
        <header><h3>本会话申请</h3><button @click="run(refresh)">刷新列表</button></header>
        <small>刷新只重读申请记录，点击“查询进度”核实最新审核结果。</small>
        <p v-if="info.records?.length === 0">本会话暂无已提交的申请。</p>
        <article v-for="d in info.records" :key="d.id">
          <b class="record-state">{{ states[d.state] || '状态暂不可用，请刷新列表' }}</b>
          <p>尾号 {{ d.suffix }} · {{ d.product }} · {{ types[d.kind] }} × {{ d.quantity }}</p>
          <small><span v-if="d.trace">追踪号 {{ d.trace }}</span> <span v-if="d.receipt"> · 申请号 {{ d.receipt }}</span></small>
          <button v-if="['ACCEPTED','UNKNOWN'].includes(d.state)" @click="act('status',d)">查询进度</button>
          <button v-if="canTransfer && d.state==='UNKNOWN'" @click="modal.close(); emit('transfer',d.id)">请人工核实</button>
        </article>
      </template>
    </fieldset>
  </dialog>
</template>
<style scoped>
dialog { margin:auto; width:min(440px,94vw); max-height:85dvh; padding:24px; border:none; border-radius:18px; color:#17364a; }
dialog::backdrop { background:#10263766 }
header { display:flex; align-items:center; justify-content:space-between; font-size:19px }
fieldset { padding:0; border:none; min-width:0 }
label { display:grid; gap:6px; margin:14px 0 }
button, select, input { font:inherit; padding:9px 12px; border-radius:8px; border:1px solid #cbd9de; background:white; color:#19425b }
button { font-size:14px; cursor:pointer }
button:disabled { opacity:.55 }
.primary { background:#07675f; color:white; margin-left:6px }
article { border-top:1px solid #dee8ea; padding:14px 0; margin-top:12px }
article button { display:block; margin-top:8px }
p { font-size:14px; line-height:1.65; color:#486273; margin:12px 0 }
[role=alert] { color:#9a3c1c }
h3 { font-size:16px; margin:20px 0 10px }
.aft-open { white-space:nowrap }
</style>
