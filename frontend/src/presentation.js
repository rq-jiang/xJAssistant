export function nearEnd({ scrollHeight, clientHeight, scrollTop }) {
  return scrollHeight - clientHeight - scrollTop <= 48
}

export function canCopy(message) {
  return !!message?.id && !String(message.id).startsWith('pending-') &&
    message.role === 'assistant' && !!message.content?.trim() &&
    message.content !== '内容因资料权限已隐藏' && !message.failureCode && !message.unverifiedCitation
}

export function unavailable(row, now = Date.now()) {
  if (!row.line || !row.product || !/^\d{4}$/.test(row.suffix) ||
      !['RETURN', 'EXCHANGE'].includes(row.kind) || !Number.isSafeInteger(row.deadline) ||
      !Number.isSafeInteger(row.available)) return '商品信息不完整'
  if (row.deadline <= now) return '已超过申请期限'
  if (row.available <= 0) return '暂无可申请数量'
  return row.reason === 'OK' ? '' : '暂不符合条件'
}

export function recheck(items, row) {
  const matches = items.filter(i => i.line === row.line && i.kind === row.kind &&
    i.product === row.product && i.suffix === row.suffix)
  const fresh = matches[0]
  if (matches.length !== 1 || unavailable(fresh) || fresh.available !== row.available ||
      fresh.deadline !== row.deadline) return -1
  return items.indexOf(fresh)
}

export function beijing(ms) {
  return Number.isSafeInteger(ms) && Math.abs(ms) <= 8.64e15
    ? new Date(ms).toLocaleString('zh-CN', { timeZone:'Asia/Shanghai', hour12:false }) : ''
}
