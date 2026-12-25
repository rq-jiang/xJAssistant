<script setup>
import { computed, ref } from 'vue'
import { unavailable, beijing } from './presentation.js'
const props = defineProps({ choice:Object })
const emit = defineEmits(['pick','manual'])
const suffix = ref('')
const visible = computed(() => props.choice.rows.filter(row => row.suffix.includes(suffix.value.trim())))
const checkedAt = ref(Date.now())
function pick(row) {
  checkedAt.value = Date.now()
  if (!unavailable(row, checkedAt.value)) emit('pick', row)
}
</script>
<template>
  <section class="order-choice" aria-label="核对售后订单">
    <template v-if="choice.rows.length">
      <strong>{{ visible.length === 1 ? '您说的是这笔订单吗？' : '请核对订单尾号，选择要办理的商品' }}</strong>
      <input v-if="choice.rows.length > 1" v-model="suffix" placeholder="输入尾号筛选" aria-label="输入尾号筛选" maxlength="4" inputmode="numeric">
      <div class="options">
        <div v-for="row in visible" :key="row.line" class="option">
          <div><b>{{ row.product }} · 尾号 {{ row.suffix }}</b>
            <small>{{ unavailable(row, checkedAt) || '可申请 ' + row.available + ' 件' }}</small>
            <small v-if="beijing(row.deadline)">截止 {{ beijing(row.deadline) }}（北京时间）</small>
          </div>
          <button v-if="!unavailable(row, checkedAt)" @click="pick(row)">是这笔，办理{{ row.kind==='RETURN'?'退货':'换货' }}</button>
        </div>
      </div>
    </template>
    <p v-if="!visible.length">{{ choice.error || '没有找到匹配的售后商品，请核对商品名称或订单尾号。' }}</p>
    <button v-if="!choice.error" class="manual" @click="$emit('manual')">查看其他订单</button>
  </section>
</template>
<style scoped>
.order-choice { margin-top:10px; padding:14px; border:1px solid #d8e6dc; border-radius:14px; background:#f7fbf8; max-width:470px; font-size:14px }
.options { max-height:288px; overflow:auto }
.option { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:8px; padding:12px; margin:8px 0; border:1px solid #deeae1; background:white; border-radius:10px; overflow-wrap:anywhere }
small { display:block; margin-top:5px; color:#4d6a5e }
button { border:none; border-radius:8px; padding:9px 12px; color:white; background:#126354; cursor:pointer }
.manual { background:transparent; color:#126354; padding:12px 0 0 }
input { display:block; margin:10px 0 2px; padding:8px; border:1px solid #cdded4; border-radius:6px; width:100%; box-sizing:border-box }
</style>
