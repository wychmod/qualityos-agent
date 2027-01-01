import { request, requestBlob } from './client'

export interface TestEvidenceView {
  evidenceId: string
  artifactId: string
  runId: string | null
  buildId: string | null
  caseId: string | null
  evidenceType: string
  mimeType: string
  sizeBytes: number
  sha256: string
  storageBackend: string
  downloadUrl: string | null
  createdAt: string | null
  projectId: string
  env: string
}

export function listTestEvidence(filters?: {
  runId?: string
  buildId?: string
  caseId?: string
  limit?: number
}): Promise<TestEvidenceView[]> {
  const params = new URLSearchParams()
  if (filters?.runId) params.set('runId', filters.runId)
  if (filters?.buildId) params.set('buildId', filters.buildId)
  if (filters?.caseId) params.set('caseId', filters.caseId)
  if (filters?.limit) params.set('limit', String(filters.limit))
  const qs = params.toString()
  return request<TestEvidenceView[]>(`/evidences${qs ? `?${qs}` : ''}`, { timeoutMs: 15_000 })
}

export function fetchEvidenceContent(
  evidenceId: string,
): Promise<{ blob: Blob; contentType: string }> {
  return requestBlob(`/evidences/${encodeURIComponent(evidenceId)}/content`, 30_000)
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
  return request<TestEvidenceView>('/evidences', {
    method: 'POST',
    form,
    timeoutMs: 60_000,
  })
}
