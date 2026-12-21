<script setup>
import { computed, onMounted, ref } from 'vue'
const props = defineProps({ api: { type: Function, required: true } })
defineEmits(['back', 'logout', 'knowledge'])
const root = '/api/admin/access'
const users = ref([]), subjects = ref([]), libraries = ref([])
const subjectId = ref(''), libraryId = ref(''), revision = ref(null)
const name = ref(''), type = ref('DEPARTMENT'), members = ref([]), grants = ref([])
const visibility = ref('RESTRICTED'), busy = ref(false), notice = ref(''), error = ref('')
const audit = ref([]), more = ref(false)
const subject = computed(() => subjects.value.find(s => s.id === subjectId.value))
const groupName = s => (s.type === 'ROLE' ? '角色 · ' : '部门 · ') + s.name
const labels = { CREATE_SUBJECT:'新建组织', MEMBERS:'调整成员', LIBRARY:'调整阅读权限', CREATE_LIBRARY:'新建知识库' }
const label = id => [...users.value,...subjects.value,...libraries.value].find(x => x.id === id)?.name || id
const summary = computed(() => visibility.value === 'PUBLIC' ? '本租户全员可读' :
  subjects.value.filter(s => grants.value.includes(s.id)).map(groupName).join('、') || '无人可读')
function selectSubject() {
  members.value = [...(subject.value?.memberIds || [])]
}
function state(text) {
  const data = JSON.parse(text)
  if (Array.isArray(data)) return data.map(label).join('、') || '无成员'
  if (data.visibility === 'PUBLIC') return '本租户全员'
  if (data.visibility) return data.subjectIds?.map(label).join('、') || '无人可读'
  return data.name || '无'
}
async function loadAudit(append) {
  const last = audit.value.at(-1)
  const query = append ? '?' + new URLSearchParams({beforeId:last.id,beforeTime:last.time}) : ''
  const page = await props.api(root + '/audit' + query)
  audit.value = append ? audit.value.concat(page.items) : page.items
  more.value = page.more
}
async function load() {
  revision.value = null
  const [people,groups,bases] = await Promise.all([
    props.api(root+'/users'),props.api(root+'/subjects'),props.api('/api/admin/knowledge-bases')])
  if (!bases.some(b => b.id === libraryId.value)) libraryId.value = bases[0]?.id || ''
  const policy = libraryId.value ? await props.api(root+'/libraries/'+libraryId.value) : null
  if (people.revision !== groups.revision || (policy && policy.revision !== groups.revision))
    throw new Error('加载期间授权已变更，请刷新。')
  users.value = people.items
  subjects.value = groups.items
  libraries.value = bases
  if (!subject.value) subjectId.value = subjects.value[0]?.id || ''
  selectSubject()
  grants.value = policy?.subjectIds || []
  visibility.value = policy?.visibility || 'RESTRICTED'
  await loadAudit(false)
  revision.value = groups.revision
}
async function run(fn, success = '') {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try {
    await fn()
    notice.value = success
  } catch (e) {
    error.value = e.message
    revision.value = null
  } finally { busy.value = false }
}
function save(path, body, method = 'PUT') {
  if (revision.value == null) return
  run(async () => {
    const result = await props.api(root+path,{method,body:JSON.stringify({...body,revision:revision.value})})
    if (method === 'POST') {
      subjectId.value = result.id
      name.value = ''
    }
    await load()
  },'已保存，后续请求按新权限读取。')
}
onMounted(() => run(load))
</script>

<template>
  <header class="topbar">
    <div class="conversation-name"><span class="brand-mark">A</span>组织与权限</div>
    <div class="topbar-actions">
      <button class="new-conversation" @click="$emit('knowledge')">知识库管理</button>
      <button class="new-conversation" @click="$emit('back')">客服问答</button>
      <button class="logout-button" @click="$emit('logout')">退出登录</button>
    </div>
  </header>
  <div class="access-scroll">
    <main class="access-panel">
      <div class="heading"><h1>资料阅读权限</h1><button :disabled="busy" @click="run(load)">刷新配置</button></div>
      <p>文档及所有版本继承知识库权限。管理员也需要获得阅读授权。</p>
      <p v-if="error" role="alert">{{ error }} 请刷新配置后核对结果。</p>
      <p v-else role="status">{{ busy ? '正在同步…' : notice || '当前授权版本 · ' + revision }}</p>
      <fieldset :disabled="busy || revision == null">
        <section>
          <h2>部门与业务角色</h2>
          <form @submit.prevent="save('/subjects',{name:name.trim(),type},'POST')">
            <select v-model="type" aria-label="类别"><option value="DEPARTMENT">部门</option><option value="ROLE">业务角色</option></select>
            <input v-model="name" placeholder="输入名称" required maxlength="100">
            <button :disabled="!name.trim()">新建</button>
          </form>
          <template v-if="subject">
            <label>维护成员<select v-model="subjectId" @change="selectSubject"><option v-for="s in subjects" :key="s.id" :value="s.id">{{ groupName(s) }}</option></select></label>
            <div class="choices">
              <label v-for="u in users" :key="u.id"><input v-model="members" type="checkbox" :value="u.id">{{ u.name }}</label>
            </div>
            <p>已选 {{ members.length }} 人。保存将影响授权给该部门或角色的所有库。</p>
            <button class="save" @click="save('/subjects/'+subjectId+'/members',{memberIds:members})">保存成员</button>
          </template>
          <p v-else>请先新建部门或业务角色，再添加成员。</p>
        </section>
        <section>
          <h2>知识库授权</h2>
          <template v-if="libraryId">
            <select v-model="libraryId" aria-label="知识库" @change="run(load)"><option v-for="b in libraries" :key="b.id" :value="b.id">{{ b.name }}</option></select>
            <div class="modes">
              <label><input v-model="visibility" type="radio" value="RESTRICTED">指定范围</label>
              <label><input v-model="visibility" type="radio" value="PUBLIC">租户内公开</label>
            </div>
            <div v-if="visibility==='RESTRICTED'" class="choices">
              <label v-for="s in subjects" :key="s.id"><input v-model="grants" type="checkbox" :value="s.id">{{ groupName(s) }}</label>
              <p v-if="!subjects.length">暂无可选部门或角色。</p>
            </div>
            <p>命中任一项即可阅读，部门之间不继承。公开后将清空原名单。</p>
            <div class="summary">保存后的范围 · {{ summary }}</div>
            <button class="save" @click="save('/libraries/'+libraryId,{visibility,subjectIds:visibility==='PUBLIC'?[]:grants})">保存阅读权限</button>
          </template>
          <p v-else>请先在知识库管理页创建知识库。</p>
        </section>
      </fieldset>
      <section class="audit">
        <h2>授权变更记录</h2>
        <p v-if="!audit.length">暂无变更记录</p>
        <article v-for="row in audit" :key="row.id">
          <span>{{ new Date(row.time).toLocaleString('zh-CN') }} · {{ label(row.actor_id) }}</span>
          <strong>{{ labels[row.action] }} · {{ label(row.object_id) }}</strong>
          <span>{{ state(row.before) }} → {{ state(row.after) }}</span>
          <small>版本 {{ row.revision }} · {{ row.trace_id }}</small>
        </article>
        <button v-if="more" :disabled="busy" @click="run(()=>loadAudit(true))">更早记录</button>
      </section>
    </main>
  </div>
</template>

<style scoped>
.access-scroll{overflow:auto;flex:1}
.access-panel{max-width:1080px;margin:auto;padding:28px 24px 64px;font-size:14px;overflow-wrap:anywhere}
.heading,.modes,form{display:flex;align-items:center;gap:12px}
.heading{justify-content:space-between}
h1,h2{margin:0;font-weight:600}h1{font-size:26px}h2{font-size:17px;margin-bottom:18px}
fieldset{padding:0;border:0;margin:20px 0;display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:20px;min-width:0}
section{background:white;border:1px solid var(--line);padding:24px;border-radius:16px}
.access-panel button,select,input:not([type=checkbox],[type=radio]){font:inherit;color:var(--forest);border:1px solid #d3ded6;border-radius:8px;background:white;padding:10px 12px;min-width:0}
.access-panel button{cursor:pointer;flex-shrink:0}.access-panel button:disabled{opacity:.55;cursor:default}
.access-panel .save{background:var(--forest);color:white;padding-inline:20px}
form{padding-bottom:20px;margin-bottom:18px;border-bottom:1px solid var(--line)}form input{flex:1}
select{width:100%}form select{width:auto}label select{margin-top:8px}
.choices{max-height:240px;overflow:auto;margin:14px 0}.choices label{display:flex;padding:7px 0;gap:6px}
input{accent-color:var(--forest)}.modes{margin:20px 0}
p,article span,small{color:#617369;line-height:1.6;font-size:13px}
[role=alert]{color:#9d3227}.summary{background:var(--sage);color:var(--forest);padding:14px;border-radius:8px;margin:14px 0}
article{display:grid;grid-template-columns:1fr 1.2fr 1.1fr;gap:6px 14px;padding:14px 0;border-top:1px solid var(--line)}
small{grid-column:1/-1;font-size:11px}
@media(max-width:760px){.logout-button{display:inline-block}fieldset,article{grid-template-columns:minmax(0,1fr)}.access-panel{padding:20px 12px}section{padding:16px}.topbar{padding:8px 12px;height:auto;flex-wrap:wrap;gap:10px}.topbar-actions{gap:10px}form{gap:6px}}
</style>
