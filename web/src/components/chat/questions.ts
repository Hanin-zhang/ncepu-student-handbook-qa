// 仅提供选题。点击后照常走鉴权、额度、检索和问答流程。
const topics = [
  { test: /转专业|转系/, items: ['转专业需要满足哪些条件？', '转专业什么时候申请？', '哪些学生不能转专业？', '转专业需要经过哪些程序？'] },
  { test: /奖学金|助学金|助学贷款/, items: ['申请奖学金有哪些要求？', '国家奖学金的评审条件是什么？', '申请助学金需要哪些材料？'] },
  { test: /补考|挂科|考试|重修|缓考/, items: ['考试不及格可以补考吗？', '如何申请缓考？', '重修成绩如何记入成绩单？', '缺考有什么后果？'] },
  { test: /休学|复学|学籍/, items: ['如何办理休学手续？', '休学期间能保留学籍吗？', '复学需要办理哪些手续？'] },
  { test: /宿舍|住宿|公寓/, items: ['宿舍有哪些用电规定？', '如何申请调换宿舍？', '退宿需要办理哪些手续？'] },
  { test: /毕业|学位|结业/, items: ['毕业需要满足哪些条件？', '申请学士学位有哪些要求？', '结业后还能申请毕业吗？'] }
]
export const commonQuestions = topics.slice(0, 4).map(t => t.items[0])

export function relatedQuestions(asked: string[]) {
  const last = asked[asked.length - 1] ?? ''
  const topic = topics.find(t => t.test.test(last))
  const normalize = (text: string) => text.replace(/[？?。\s]/g, '')
  const seen = new Set(asked.map(normalize))
  return topic?.items.filter(item => !seen.has(normalize(item))).slice(0, 3) ?? []
}
