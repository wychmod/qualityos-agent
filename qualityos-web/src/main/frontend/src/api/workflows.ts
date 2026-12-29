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
  errorMessage: string | null
  durationMs: number
}

export interface WorkflowRunDetailView {
  run: WorkflowRunView
  nodeExecutions: WorkflowNodeExecutionView[]
}

const RUN_LIMIT = 50

export function listWorkflowDefinitions(): Promise<WorkflowDefinitionView[]> {
  return request<WorkflowDefinitionView[]>('/workflows', { timeoutMs: 15_000 })
}

export function listWorkflowRuns(): Promise<WorkflowRunView[]> {
  return request<WorkflowRunView[]>(`/workflow-runs?limit=${RUN_LIMIT}`, { timeoutMs: 15_000 })
}

export function getWorkflowRun(workflowRunId: string): Promise<WorkflowRunDetailView> {
  return request<WorkflowRunDetailView>(
    `/workflow-runs/${encodeURIComponent(workflowRunId)}`,
    { timeoutMs: 15_000 },
  )
}
