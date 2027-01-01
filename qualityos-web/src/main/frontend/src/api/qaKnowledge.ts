import { request } from './client'
import type { QaDocTypeValue } from '../utils/qaConsole'

export interface QaKnowledgeDocumentItem {
  docId: string
  projectId: string
  env: string
  sourceKey: string
  docType: QaDocTypeValue
  version: string | null
  tags: string[]
  chunkCount?: number
  updatedAt?: string
  createdAt?: string
}

export interface QaKnowledgeHitItem {
  chunkId?: string
  docId?: string
  sourceKey: string
  docType?: string
  version?: string | null
  tags?: string[]
  score: number
  content: string
  snippet?: string
}

export interface QaKnowledgeSearchResponse {
  hits: QaKnowledgeHitItem[]
  degraded?: boolean
  degradeReason?: string | null
}

export interface QaDocumentIngestPayload {
  sourceKey: string
  docType: QaDocTypeValue
  version?: string
  tags?: string[]
  content: string
}

export function listQaDocuments(filters?: {
  docType?: string
  version?: string
  sourceKey?: string
}): Promise<QaKnowledgeDocumentItem[]> {
  const params = new URLSearchParams()
  if (filters?.docType) params.set('docType', filters.docType)
  if (filters?.version) params.set('version', filters.version)
  if (filters?.sourceKey) params.set('sourceKey', filters.sourceKey)
  const qs = params.toString()
  return request<QaKnowledgeDocumentItem[]>(`/knowledge/documents${qs ? `?${qs}` : ''}`, {
    timeoutMs: 15_000,
  })
}

export function ingestQaDocument(payload: QaDocumentIngestPayload): Promise<unknown> {
  return request<unknown>('/knowledge/documents', {
    method: 'POST',
    body: payload,
    timeoutMs: 30_000,
  })
}

export function deleteQaDocument(docId: string): Promise<void> {
  return request<void>(`/knowledge/documents/${encodeURIComponent(docId)}`, {
    method: 'DELETE',
    timeoutMs: 15_000,
  })
}

export function searchQaKnowledge(payload: {
  query: string
  docType?: string
  version?: string
  tag?: string
  topK?: number
}): Promise<QaKnowledgeSearchResponse> {
  return request<QaKnowledgeSearchResponse>('/knowledge/search', {
    method: 'POST',
    body: payload,
    timeoutMs: 20_000,
  })
}
