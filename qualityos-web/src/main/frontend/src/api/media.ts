import { API_BASE, bearerToken, request, scopeHeaders } from './client'
import type { MediaView } from '../types/api'

/**
 * PRD-Q04：受管媒体上传与鉴权预览。
 *
 * <p>两条铁律：
 *
 * 1. **凭据只走请求头**：缩略图用 `fetch` + `Authorization` / `X-Project-Id` / `X-Env` 头取 blob，再
 *    `URL.createObjectURL` 交给 `<img :src>`——绝不把 token 拼进 query string（会进浏览器历史与日志）。
 * 2. **零 `v-html`**：预览只经 `<img>` 渲染，图片本体不会被当成 HTML 解析。
 *
 * 所有请求都复用 `./client` 的 `scopeHeaders()` 与 `bearerToken()`，因此项目 / 环境切换与全局设置始终一致。
 */

/** 上传一张图片，登记为受管附件。 */
export function uploadMedia(
  file: File,
  options: { sessionId?: string; altText?: string; detailLevel?: string } = {},
): Promise<MediaView> {
  const form = new FormData()
  form.append('file', file, file.name)
  if (options.sessionId) {
    form.append('sessionId', options.sessionId)
  }
  if (options.altText) {
    form.append('altText', options.altText)
  }
  if (options.detailLevel) {
    form.append('detailLevel', options.detailLevel)
  }
  return request<MediaView>('/media', { method: 'POST', form, timeoutMs: 60_000 })
}

/** 媒体原始字节的下载地址（仅用于状态提示 / 排错，**不要**直接放进 `<img :src>`）。 */
export function mediaPath(mediaId: string): string {
  return `${API_BASE}/media/${encodeURIComponent(mediaId)}`
}

/**
 * 带凭据取图并转成对象 URL。
 *
 * <p>返回的 URL 必须由调用方在组件卸载与会话切换时 `URL.revokeObjectURL`，否则每次切会话都会泄漏一份图片内存。
 */
export async function fetchMediaObjectUrl(mediaId: string): Promise<string> {
  const headers: Record<string, string> = { ...scopeHeaders() }
  const token = bearerToken()
  if (token.length > 0) {
    headers.Authorization = `Bearer ${token}`
  }
  const response = await fetch(mediaPath(mediaId), { headers, credentials: 'same-origin' })
  if (!response.ok) {
    throw new Error(`加载图片失败（HTTP ${response.status}）`)
  }
  const blob = await response.blob()
  return URL.createObjectURL(blob)
}

/** 前端本地预览（上传前）：同样必须由调用方 revoke。 */
export function localPreviewUrl(file: File): string {
  return URL.createObjectURL(file)
}
