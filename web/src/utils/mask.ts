/**
 * 展示层脱敏：界面上不回显邮箱、验证码、密码。
 * 注意这只防「截屏 / 录屏 / 页面文案回显」，防不了网络抓包——请求体是否加密取决于传输层（见 README 的 HTTPS 说明）。
 */
export const MASK = '*****'

/** 有值就显示星号，没值就留空（用于失焦后的输入框展示）。 */
export function maskIfPresent(value: string | null | undefined): string {
  return value ? MASK : ''
}

const EMAIL_RE = /[\w.+-]+@[\w-]+\.[\w.-]+/g
/** 邮箱验证码固定 6 位；只脱敏 6 位连续数字，避免误伤「剩余 60 秒」这类文案。 */
const CODE_RE = /\b\d{6}\b/g

/** 后端文案里若回显了邮箱或验证码，展示前统一替换成星号。 */
export function sanitizeMessage(message: string | null | undefined): string {
  if (!message) return ''
  return message.replace(EMAIL_RE, MASK).replace(CODE_RE, MASK)
}
