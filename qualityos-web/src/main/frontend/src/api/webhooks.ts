import { request } from './client'

export interface WebhookDeliveryView {
  deliveryId: string
  runId: string
  projectId?: string
  env?: string
  callbackUrl: string
  status: string
  httpStatus: number | null
  attemptCount: number
  payloadJson: string | null
  lastError: string | null
  createdAt: string
  updatedAt: string | null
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
