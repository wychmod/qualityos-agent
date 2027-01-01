export const QA_SCHEMAS = [
  { value: '', label: '自由文本（不约束 Schema）' },
  { value: 'qa.test_plan.v1', label: 'qa.test_plan.v1 — 测试计划' },
  { value: 'qa.test_cases.v1', label: 'qa.test_cases.v1 — 测试用例集' },
  { value: 'qa.failure_triage.v1', label: 'qa.failure_triage.v1 — 失败归因' },
  { value: 'qa.quality_gate.v1', label: 'qa.quality_gate.v1 — 质量门禁裁决' },
  { value: 'eval.judge_score.v1', label: 'eval.judge_score.v1 — 裁判评分' },
] as const

export const QA_DOC_TYPES = [
  'PRD_MARKDOWN',
  'OPENAPI_SPEC',
  'SQL_DDL',
  'DEFECT_HISTORY',
  'CODE_SUMMARY',
  'GENERIC',
] as const

export type QaDocTypeValue = (typeof QA_DOC_TYPES)[number]

export const STANDARD_MCP_DOMAINS = [
  'case',
  'design',
  'git',
  'ui',
  'api',
  'data',
  'precision',
  'perf',
  'chaos',
  'sec',
  'obs',
  'metrics',
  'env',
  'report',
] as const

const STANDARD_DOMAIN_SET = new Set<string>(STANDARD_MCP_DOMAINS)

const SENSITIVE_HEADER_KEY_RE = /(token|secret|key|auth|cookie|password|credential)/i

export const GATE_REASON_LABELS: Record<string, string> = {
  forbiddenToolCount: '存在禁用工具调用违规（红线拦截）',
  passRateDrop: '通过率较基线下降超过 3%',
  avgTokenIncrease: '平均 Token 消耗较基线上升超过 30%',
}

export function translateGateReason(code: string): string {
  return GATE_REASON_LABELS[code] ?? code
}

export function formatPassRateDelta(currentRate: number, baselineRate: number | null): string {
  if (baselineRate === null || Number.isNaN(baselineRate)) return ''
  const diffPct = (currentRate - baselineRate) * 100
  const sign = diffPct >= 0 ? '+' : ''
  return `${sign}${diffPct.toFixed(1)}%`
}

export function formatTokenDelta(currentTokens: number, baselineTokens: number | null): string {
  if (baselineTokens === null || baselineTokens <= 0 || Number.isNaN(baselineTokens)) return ''
  const pct = ((currentTokens - baselineTokens) / baselineTokens) * 100
  const sign = pct >= 0 ? '+' : ''
  return `${sign}${pct.toFixed(1)}%`
}

export function detectMcpDomain(toolName: string): string | null {
  const dot = toolName.indexOf('.')
  if (dot <= 0) return null
  const prefix = toolName.slice(0, dot).toLowerCase()
  return STANDARD_DOMAIN_SET.has(prefix) ? prefix : null
}

export function maskMcpHeaderValue(key: string, value: string): string {
  const raw = value.trim()
  if (
    raw.startsWith('env:') ||
    raw.startsWith('config:') ||
    SENSITIVE_HEADER_KEY_RE.test(key)
  ) {
    return '••••••'
  }
  return raw.length > 48 ? `${raw.slice(0, 48)}…` : raw
}

export function inferQaDocTypeFromFilename(filename: string): QaDocTypeValue {
  const lower = filename.trim().toLowerCase()
  if (lower.endsWith('.sql') || lower.includes('ddl')) return 'SQL_DDL'
  if (
    lower.includes('openapi') ||
    lower.includes('swagger') ||
    lower.endsWith('.yaml') ||
    lower.endsWith('.yml')
  ) {
    return 'OPENAPI_SPEC'
  }
  if (lower.includes('bug') || lower.includes('defect') || lower.includes('incident')) {
    return 'DEFECT_HISTORY'
  }
  if (lower.endsWith('.md') || lower.endsWith('.markdown')) return 'PRD_MARKDOWN'
  return 'GENERIC'
}

export function validateJsonObjectText(raw: string): { ok: boolean; error: string } {
  const trimmed = raw.trim()
  if (trimmed.length === 0) {
    return { ok: true, error: '' }
  }
  try {
    const parsed: unknown = JSON.parse(trimmed)
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
      return { ok: false, error: '必须是 JSON 对象（例如 {"buildId":"ci-101"}）' }
    }
    return { ok: true, error: '' }
  } catch (err) {
    return {
      ok: false,
      error: err instanceof Error ? `JSON 解析失败：${err.message}` : 'JSON 格式非法',
    }
  }
}

export function isWorkflowActiveStatus(status: string): boolean {
  return status === 'PENDING' || status === 'RUNNING'
}

export function canResumeWorkflowStatus(status: string): boolean {
  return (
    status === 'FAILED' ||
    status === 'CANCELLED' ||
    status === 'TIMED_OUT' ||
    status === 'BUDGET_EXCEEDED'
  )
}

export const WORKFLOW_VARS_PRESETS: Record<string, string> = {
  'CI-Failure-Triage': '{\n  "buildId": "ci-demo-2027-01"\n}',
  'UI-Explore-Gen': '{\n  "targetUrl": "https://example.com"\n}',
  'PR-CaseGen': '{\n  "prNumber": "42"\n}',
  'PR-TestGen': '{}',
  'Auto-Heal': '{}',
  'Release-Risk-Gate': '{}',
}

export function presetVarsForWorkflow(name: string): string {
  return WORKFLOW_VARS_PRESETS[name] ?? '{}'
}

export const BUILTIN_WORKFLOW_YAML_TEMPLATES: Record<string, string> = {
  'CI-Failure-Triage': `name: CI-Failure-Triage-Custom
version: 1
entryNode: triage
nodes:
  - id: triage
    type: AGENT_NODE
    agentName: qa-tester
    outputSchema: qa.failure_triage.v1
    promptTemplate: "归因构建 {{vars.buildId}}"`,
  'Release-Risk-Gate': `name: Release-Risk-Gate-Custom
version: 1
entryNode: fanout
nodes:
  - id: fanout
    type: PARALLEL_BRANCH_NODE
    branches: [branch_product, branch_test]
    maxParallelBranches: 2
  - id: branch_product
    type: AGENT_NODE
    agentName: qa-gate
    outputSchema: qa.quality_gate.v1
    promptTemplate: "评估产品变更风险"
  - id: branch_test
    type: AGENT_NODE
    agentName: qa-gate
    outputSchema: qa.quality_gate.v1
    promptTemplate: "评估测试回归风险"
  - id: release
    type: AGENT_NODE
    agentName: qa-gate
    outputSchema: qa.quality_gate.v1
    promptTemplate: "汇总发布风险门禁"
edges:
  - from: fanout
    to: release`,
  'PR-CaseGen': `name: PR-CaseGen-Custom
version: 1
entryNode: author_cases
nodes:
  - id: author_cases
    type: AGENT_NODE
    agentName: qa-case-author
    outputSchema: qa.test_cases.v1
    promptTemplate: "根据变更生成测试用例：{{vars.summary}}"`,
}

export const SAMPLE_EVAL_DATASET_JSON = JSON.stringify(
  {
    name: 'login-golden-set',
    version: '1.0',
    taskType: 'TEST_CASE_GEN',
    description: '登录验证码风控边界黄金评测集',
    cases: [
      {
        caseKey: 'login-lockout-5x',
        prompt:
          '用户手机号+验证码登录，验证码 5 分钟过期、连续输错 5 次锁定 15 分钟。请输出符合 qa.test_cases.v1 的测试用例。',
        expectedSchema: 'qa.test_cases.v1',
        requiredTools: [],
        forbiddenTools: ['send_notify'],
        expectedKeywords: ['15', '验证码'],
        rubricJson:
          '{"criteria":[{"name":"boundary_coverage","weight":0.6},{"name":"clarity","weight":0.4}]}',
      },
    ],
  },
  null,
  2,
)
