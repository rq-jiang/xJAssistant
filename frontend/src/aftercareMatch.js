// Only the current input is used. Never resolve a full order number by suffix alone.
export function matchItems(text, kind, items, verifiedFullNumber = false) {
  const input = text.normalize('NFKC').replace(/\s/g, '')
  const numbers = input.match(/\d{4,}/g) || []
  const number = numbers[0]
  if (numbers.length > 1 || (number && number.length !== 4 &&
      (!verifiedFullNumber || number.length < 6 || number.length > 16))) return []
  const products = items.filter(row => row.kind === kind)
  const named = products.filter(row => input.includes(row.product.replace(/^模拟/, '')))
  const remaining = input.replace(/(?:ORD-)?\d+/ig, '')
    .replace(/其中一件|退换货|退货|换货|申请|办理|售后|订单号|订单|单号|尾号|编号|商品|货品|这笔|那笔|这单|那单|这件|那件|这个|那个|帮忙|可以|一下|请问|想要|帮我|给我|买的|[我要想能把将对请退换掉了的吗呢货]/g, '')
    .replace(/[\p{P}\p{S}]/gu, '')
  if (!named.length && remaining) return []
  const matches = (named.length ? named : products).filter(row => !number || row.suffix === number.slice(-4))
  return number?.length > 4 && matches.length !== 1 ? [] : matches
}
