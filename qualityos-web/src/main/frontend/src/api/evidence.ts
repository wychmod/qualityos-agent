import { request, requestBlob } from './client'

export interface TestEvidenceView {
  evidenceId: string
  runId: string
  projectId: string
  env: string
  evidenceType: string
  filename: string
  contentType: string
  sizeBytes: number
  sha256: string
  createdAt: string
}

export function listTestEvidence(filters?: {
  runId?: string
  evidenceType?: string
  limit?: number
}): Promise<TestEvidenceView[]> {
  const params = new URLSearchParams()
  if (filters?.runId) params.set('runId', filters.runId)
  if (filters?.evidenceType) params.set('evidenceType', filters.evidenceType)
  if (filters?.limit) params.set('limit', String(filters.limit))
  const qs = params.toString()
  return request<TestEvidenceView[]>(`/evidence${qs ? `?${qs}` : ''}`, { timeoutMs: 15_000 })
}

export function fetchEvidenceContent(
  evidenceId: string,
): Promise<{ blob: Blob; contentType: string }> {
  return requestBlob(`/evidence/${encodeURIComponent(evidenceId)}/content`, 30_000)
}

export function uploadTestEvidence(
  runId: string,
  evidenceType: string,
  file: File,
): Promise<TestEvidenceView> {
  const form = new FormData()
  form.append('runId', runId)
  form.append('evidenceType', evidenceType)
  form.append('file', file)
  return request<TestEvidenceView>('/evidence', {
    method: 'POST',
    form,
    timeoutMs: 60_000,
  })
}
