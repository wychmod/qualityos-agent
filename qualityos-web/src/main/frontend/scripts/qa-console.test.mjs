/**
 * Q10（075-vue-qa-console-features）前端自动化回归：
 * - QA 结构化契约、6 种 QA 文档类型与 14 域 MCP 协议识别
 * - MCP 自定义 HTTP Header 敏感值脱敏
 * - 评测回归门禁原因中文翻译、基线 Δ 格式化
 * - 工作流 JSON 对象校验、状态判定与预置变量
 * - 测开文档类型推断
 * - Q10 新增页面与组件零 v-html / 零 eval 安全检查
 */
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

import {
  QA_DOC_TYPES,
  QA_SCHEMAS,
  STANDARD_MCP_DOMAINS,
  canResumeWorkflowStatus,
  detectMcpDomain,
  formatPassRateDelta,
  formatTokenDelta,
  inferQaDocTypeFromFilename,
  isWorkflowActiveStatus,
  maskMcpHeaderValue,
  presetVarsForWorkflow,
  translateGateReason,
  validateJsonObjectText,
} from '../src/utils/qaConsole.ts'

const here = dirname(fileURLToPath(import.meta.url))
const frontendRoot = resolve(here, '..')

test('内置 5 个 QA 结构化输出契约、6 种 QA 文档类型与 14 域 MCP 协议清单完整', () => {
  assert.equal(QA_SCHEMAS.length, 6)
  assert.ok(QA_SCHEMAS.some((s) => s.value === 'qa.test_cases.v1'))
  assert.ok(QA_SCHEMAS.some((s) => s.value === 'qa.quality_gate.v1'))
  assert.ok(QA_SCHEMAS.some((s) => s.value === 'eval.judge_score.v1'))

  assert.equal(QA_DOC_TYPES.length, 6)
  assert.deepEqual([...QA_DOC_TYPES], [
    'PRD_MARKDOWN',
    'OPENAPI_SPEC',
    'SQL_DDL',
    'DEFECT_HISTORY',
    'CODE_SUMMARY',
    'GENERIC',
  ])

  assert.equal(STANDARD_MCP_DOMAINS.length, 14)
})

test('detectMcpDomain 准确识别 14 域测开 MCP 工具前缀，内置工具返回 null', () => {
  assert.equal(detectMcpDomain('git.get_diff'), 'git')
  assert.equal(detectMcpDomain('case.create_case'), 'case')
  assert.equal(detectMcpDomain('perf.start_load_test'), 'perf')
  assert.equal(detectMcpDomain('precision.diff_coverage'), 'precision')
  assert.equal(detectMcpDomain('chaos.inject_latency'), 'chaos')
  assert.equal(detectMcpDomain('report.publish_summary'), 'report')
  assert.equal(detectMcpDomain('read_file'), null)
  assert.equal(detectMcpDomain('unknown.tool'), null)
})

test('maskMcpHeaderValue 对敏感键与 env:/config: 引用严格脱敏', () => {
  assert.equal(maskMcpHeaderValue('Authorization', 'Bearer sk-live-secret-123456'), '••••••')
  assert.equal(maskMcpHeaderValue('X-Api-Key', 'secret-token'), '••••••')
  assert.equal(maskMcpHeaderValue('X-Custom', 'env:MY_SECRET'), '••••••')
  assert.equal(maskMcpHeaderValue('X-Tenant', 'qa-team-alpha'), 'qa-team-alpha')
})

test('translateGateReason 将评测门禁失败码转为可读中文说明', () => {
  assert.match(translateGateReason('forbiddenToolCount'), /禁用工具/)
  assert.match(translateGateReason('passRateDrop'), /通过率/)
  assert.match(translateGateReason('avgTokenIncrease'), /Token/)
  assert.equal(translateGateReason('CUSTOM_CODE'), 'CUSTOM_CODE')
})

test('基线对比 Δ 格式化正负号与空基线回退正确', () => {
  assert.equal(formatPassRateDelta(0.95, 0.9), '+5.0%')
  assert.equal(formatPassRateDelta(0.85, 0.9), '-5.0%')
  assert.equal(formatPassRateDelta(0.9, null), '')

  assert.equal(formatTokenDelta(1300, 1000), '+30.0%')
  assert.equal(formatTokenDelta(800, 1000), '-20.0%')
  assert.equal(formatTokenDelta(800, null), '')
})

test('validateJsonObjectText 校验合法 JSON 对象并拒绝数组和畸形文本', () => {
  assert.equal(validateJsonObjectText('{"branch":"main","limit":10}').ok, true)
  assert.equal(validateJsonObjectText('   ').ok, true)
  assert.equal(validateJsonObjectText('[1,2,3]').ok, false)
  assert.equal(validateJsonObjectText('{bad json').ok, false)
})

test('工作流活跃/可续跑状态判定与预置变量正确', () => {
  assert.equal(isWorkflowActiveStatus('PENDING'), true)
  assert.equal(isWorkflowActiveStatus('RUNNING'), true)
  assert.equal(isWorkflowActiveStatus('COMPLETED'), false)

  assert.equal(canResumeWorkflowStatus('FAILED'), true)
  assert.equal(canResumeWorkflowStatus('CANCELLED'), true)
  assert.equal(canResumeWorkflowStatus('TIMED_OUT'), true)
  assert.equal(canResumeWorkflowStatus('COMPLETED'), false)

  assert.match(presetVarsForWorkflow('CI-Failure-Triage'), /buildId/)
  assert.equal(presetVarsForWorkflow('Unknown-WF'), '{}')
})

test('inferQaDocTypeFromFilename 按文件名智能推断测开文档类型', () => {
  assert.equal(inferQaDocTypeFromFilename('schema.sql'), 'SQL_DDL')
  assert.equal(inferQaDocTypeFromFilename('order-openapi.yaml'), 'OPENAPI_SPEC')
  assert.equal(inferQaDocTypeFromFilename('bug-1042-null-pointer.txt'), 'DEFECT_HISTORY')
  assert.equal(inferQaDocTypeFromFilename('checkout-prd.md'), 'PRD_MARKDOWN')
  assert.equal(inferQaDocTypeFromFilename('notes.txt'), 'GENERIC')
})

test('Q10 新增页面与组件不含 v-html 或不安全动态执行', () => {
  const files = [
    'src/pages/WorkflowsPage.vue',
    'src/pages/EvalPage.vue',
    'src/pages/OperationsPage.vue',
    'src/components/WorkflowStartDrawer.vue',
    'src/components/WorkflowRegisterDrawer.vue',
    'src/components/EvalImportDrawer.vue',
    'src/components/EvalStartDrawer.vue',
    'src/components/QaKnowledgePanel.vue',
    'src/components/EvidencePreviewModal.vue',
  ]
  for (const rel of files) {
    const content = readFileSync(resolve(frontendRoot, rel), 'utf8')
    assert.equal(content.includes('v-html'), false, `${rel} 不得使用 v-html`)
    assert.equal(/\beval\s*\(/.test(content), false, `${rel} 不得使用 eval()`)
  }
})

test('Q10 前后端 API 路径与响应字段契约防回归检查', () => {
  const evidenceApi = readFileSync(resolve(frontendRoot, 'src/api/evidence.ts'), 'utf8')
  assert.match(evidenceApi, /\/evidences/, 'evidence.ts 必须使用复数路径 /evidences')
  assert.equal(evidenceApi.includes("'/evidence'"), false, '禁止单数路径 /evidence')
  assert.equal(evidenceApi.includes("`/evidence/"), false, '禁止单数路径 /evidence/')
  assert.match(evidenceApi, /mimeType:\s*string/, 'TestEvidenceView 必须使用后端字段 mimeType')

  const webhookApi = readFileSync(resolve(frontendRoot, 'src/api/webhooks.ts'), 'utf8')
  assert.match(webhookApi, /FAILED_SANDBOX/, 'Webhook 枚举必须包含 FAILED_SANDBOX')
  assert.match(webhookApi, /DEAD_LETTER/, 'Webhook 枚举必须包含 DEAD_LETTER')
  assert.equal(webhookApi.includes("'FAILED'"), false, 'Webhook 枚举不得包含后端不存在的 FAILED')
  assert.match(webhookApi, /lastHttpStatus/, 'WebhookDeliveryView 必须对齐 lastHttpStatus')

  const qaKbApi = readFileSync(resolve(frontendRoot, 'src/api/qaKnowledge.ts'), 'utf8')
  assert.match(qaKbApi, /degradedMode/, 'QA 知识库检索响应必须对齐 degradedMode')
})
