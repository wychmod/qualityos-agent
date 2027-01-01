import { request } from './client'

export type EvalTaskType = 'TEST_CASE_GEN' | 'FAILURE_TRIAGE' | 'AUTO_HEAL' | 'RISK_GATE'

export interface EvalDatasetView {
  datasetId: string
  projectId: string
  name: string
  version: string
  taskType: EvalTaskType
  description: string | null
  createdAt: string
}

export interface EvalCaseView {
  caseId: string
  datasetId: string
  caseKey: string
  prompt: string
  contextJson: string | null
  expectedSchema: string | null
  requiredTools: string[]
  forbiddenTools: string[]
  expectedKeywords: string[]
  rubricJson: string | null
  maxTokens: number | null
  maxLatencyMs: number | null
}

export interface EvalDatasetDetailView {
  dataset: EvalDatasetView
  cases: EvalCaseView[]
}

export interface EvalRunView {
  evalRunId: string
  datasetId: string
  projectId: string
  env: string
  targetType: string
  targetName: string
  baselineEvalRunId: string | null
  gateStatus: 'GATE_PASSED' | 'GATE_FAILED'
  gateReasons: string[]
  totalCases: number
  passedCases: number
  passRate: number
  avgScore: number
  avgTokens: number
  forbiddenToolCount: number
  startedAt: string
  finishedAt: string | null
}

export interface EvalCaseResultView {
  resultId: string
  evalRunId: string
  caseId: string
  childRunId: string
  passed: boolean
  deterministicScore: number
  judgeScore: number | null
  judgeStatus: 'SCORED' | 'SKIPPED' | 'JUDGE_ERROR'
  judgeDetailsJson: string | null
  finalScore: number
  schemaValid: boolean
  requiredToolsHit: boolean
  forbiddenToolViolations: number
  totalTokens: number
  durationMs: number
  failureReasons: string[]
}

export interface EvalRunDetailView {
  run: EvalRunView
  results: EvalCaseResultView[]
}

export interface ImportEvalCasePayload {
  caseKey: string
  prompt: string
  contextJson?: string | null
  expectedSchema?: string | null
  requiredTools?: string[]
  forbiddenTools?: string[]
  expectedKeywords?: string[]
  rubricJson?: string | null
  maxTokens?: number | null
  maxLatencyMs?: number | null
}

export interface ImportEvalDatasetPayload {
  name: string
  version?: string
  taskType: EvalTaskType
  description?: string
  cases: ImportEvalCasePayload[]
}

export interface StartEvalPayload {
  datasetId: string
  targetType: 'AGENT' | 'WORKFLOW'
  targetName: string
  baselineEvalRunId?: string | null
  judgeProfile?: string | null
  maxTotalTokens?: number | null
}

export function listEvalDatasets(): Promise<EvalDatasetView[]> {
  return request<EvalDatasetView[]>('/eval/datasets', { timeoutMs: 15_000 })
}

export function getEvalDatasetDetail(datasetId: string): Promise<EvalDatasetDetailView> {
  return request<EvalDatasetDetailView>(`/eval/datasets/${encodeURIComponent(datasetId)}`, {
    timeoutMs: 15_000,
  })
}

export function importEvalDataset(payload: ImportEvalDatasetPayload): Promise<EvalDatasetView> {
  return request<EvalDatasetView>('/eval/datasets', {
    method: 'POST',
    body: payload,
    timeoutMs: 20_000,
  })
}

export function listEvalRuns(datasetId?: string, limit = 50): Promise<EvalRunView[]> {
  const params = new URLSearchParams()
  params.set('limit', String(limit))
  if (datasetId) params.set('datasetId', datasetId)
  return request<EvalRunView[]>(`/eval/runs?${params.toString()}`, { timeoutMs: 15_000 })
}

export function startEvalRun(payload: StartEvalPayload): Promise<EvalRunDetailView> {
  return request<EvalRunDetailView>('/eval/runs', {
    method: 'POST',
    body: payload,
    timeoutMs: 300_000,
  })
}

export function getEvalRunDetail(evalRunId: string): Promise<EvalRunDetailView> {
  return request<EvalRunDetailView>(`/eval/runs/${encodeURIComponent(evalRunId)}`, {
    timeoutMs: 15_000,
  })
}
