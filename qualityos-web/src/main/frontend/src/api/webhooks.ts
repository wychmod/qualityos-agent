import { request } from './client'

export const WEBHOOK_DELIVERY_STATUSES = [
  'PENDING',
  'DISPATCHING',
  'RETRYING',
  'DELIVERED',
  'DEAD_LETTER',
  'FAILED_SANDBOX',
] as const

export type WebhookDeliveryStatusValue = (typeof WEBHOOK_DELIVERY_STATUSES)[number]

export interface WebhookDeliveryView {
  deliveryId: string
  runId: string
  projectId: string
  env: string
  status: string
  attemptCount: number
  maxAttempts: number
  nextRetryAt: string | null
  lastHttpStatus: number | null
  lastError: string | null
  headerNames: string[]
  createdAt: string | null
  updatedAt: string | null
}

export function canReplayWebhookStatus(status: string): boolean {
  return status === 'DEAD_LETTER' || status === 'FAILED_SANDBOX'
}

export function listWebhookDeliveries(filters?: {
  runId?: string
  status?: string
  limit?: number
}): Promise<WebhookDeliveryView[]> {
  const params = new URLSearchParams()
  if (filters?.runId) params.set('runId', filters.runId)
  if (filters?.status) params.set('status', filters.status)
  if (filters?.limit) params.set('limit', String(filters.limit))
  const qs = params.toString()
  return request<WebhookDeliveryView[]>(`/webhooks/deliveries${qs ? `?${qs}` : ''}`, {
    timeoutMs: 15_000,
  })
}

export function replayWebhookDelivery(deliveryId: string): Promise<WebhookDeliveryView> {
  return request<WebhookDeliveryView>(
    `/webhooks/deliveries/${encodeURIComponent(deliveryId)}/replay`,
    { method: 'POST', timeoutMs: 20_000 },
  )
}
