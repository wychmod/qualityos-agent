import { request } from './client'

export interface WorkflowDefinitionView {
  id: string
  projectId: string
  name: string
  version: number
  builtin: boolean
  entryNode: string | null
}

export interface WorkflowRunView {
  workflowRunId: string
  workflowName: string
  workflowVersion: number
  projectId: string
  env: string
  traceId: string
  status: string
  stopReason: string | null
  outputJson: string | null
  promptTokens: number
  completionTokens: number
  cacheReadTokens: number
  resumeCount: number
  startedAt: string
  finishedAt: string | null
}

export interface WorkflowNodeExecutionView {
  executionId: string
  nodeId: string
  nodeType: string
  attempt: number
  status: string
  childRunId: string | null
  outputJson?: string | null
  errorMessage: string | null
  durationMs: number
}

export interface WorkflowRunDetailView {
  run: WorkflowRunView
  nodeExecutions: WorkflowNodeExecutionView[]
}

export interface WorkflowStartPayload {
  vars?: string
  async?: boolean
  maxTotalTokens?: number | null
  maxTimeoutSeconds?: number | null
  callbackUrl?: string | null
}

const RUN_LIMIT = 50

export function listWorkflowDefinitions(): Promise<WorkflowDefinitionView[]> {
  return request<WorkflowDefinitionView[]>('/workflows', { timeoutMs: 15_000 })
}

export function registerWorkflow(document: string): Promise<WorkflowDefinitionView> {
  return request<WorkflowDefinitionView>('/workflows', {
    method: 'POST',
    body: { document },
    timeoutMs: 15_000,
  })
}

export function startWorkflow(
  name: string,
  payload: WorkflowStartPayload,
): Promise<WorkflowRunDetailView> {
  return request<WorkflowRunDetailView>(`/workflows/${encodeURIComponent(name)}/runs`, {
    method: 'POST',
    body: payload,
    timeoutMs: payload.async ? 20_000 : 120_000,
  })
}

export function listWorkflowRuns(filters?: {
  status?: string
  workflowName?: string
  limit?: number
}): Promise<WorkflowRunView[]> {
  const params = new URLSearchParams()
  params.set('limit', String(filters?.limit ?? RUN_LIMIT))
  if (filters?.status) params.set('status', filters.status)
  if (filters?.workflowName) params.set('workflowName', filters.workflowName)
  return request<WorkflowRunView[]>(`/workflow-runs?${params.toString()}`, { timeoutMs: 15_000 })
}

export function getWorkflowRun(workflowRunId: string): Promise<WorkflowRunDetailView> {
  return request<WorkflowRunDetailView>(
    `/workflow-runs/${encodeURIComponent(workflowRunId)}`,
    { timeoutMs: 15_000 },
  )
}

export function cancelWorkflowRun(workflowRunId: string): Promise<WorkflowRunDetailView> {
  return request<WorkflowRunDetailView>(
    `/workflow-runs/${encodeURIComponent(workflowRunId)}/cancel`,
    { method: 'POST', timeoutMs: 15_000 },
  )
}

export function resumeWorkflowRun(workflowRunId: string): Promise<WorkflowRunDetailView> {
  return request<WorkflowRunDetailView>(
    `/workflow-runs/${encodeURIComponent(workflowRunId)}/resume`,
    { method: 'POST', timeoutMs: 120_000 },
  )
}
