<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip, { type StatusTone } from '../components/StatusChip.vue'
import UiButton from '../components/UiButton.vue'
import UiCodeBlock from '../components/UiCodeBlock.vue'
import WorkflowRegisterDrawer from '../components/WorkflowRegisterDrawer.vue'
import WorkflowStartDrawer from '../components/WorkflowStartDrawer.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  cancelWorkflowRun,
  getWorkflowRun,
  listWorkflowDefinitions,
  listWorkflowRuns,
  resumeWorkflowRun,
  type WorkflowDefinitionView,
  type WorkflowNodeExecutionView,
  type WorkflowRunDetailView,
  type WorkflowRunView,
} from '../api/workflows'
import { refreshTick } from '../composables/useRefreshSignal'
import { pushToast, reportError } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'
import { canResumeWorkflowStatus, isWorkflowActiveStatus } from '../utils/qaConsole'

const definitions = ref<WorkflowDefinitionView[]>([])
const runs = ref<WorkflowRunView[]>([])
const detail = ref<WorkflowRunDetailView | null>(null)
const selectedId = ref('')
const selectedNodeId = ref('')
const statusFilter = ref('')
const nameFilter = ref('')

const loading = ref(false)
const detailLoading = ref(false)
const actionLoading = ref(false)
const error = ref<ApiError | null>(null)
const detailError = ref<ApiError | null>(null)

const startDrawerOpen = ref(false)
const startTargetName = ref('')
const registerDrawerOpen = ref(false)
const cancelConfirmOpen = ref(false)

let pollTimer: number | null = null

const selectedNode = computed<WorkflowNodeExecutionView | null>(() => {
  const nodes = detail.value?.nodeExecutions ?? []
  return nodes.find((n) => n.executionId === selectedNodeId.value) ?? nodes[0] ?? null
})

function tone(status: string): StatusTone {
  if (status === 'SUCCEEDED') return 'success'
  if (status === 'FAILED' || status === 'BUDGET_EXCEEDED') return 'failure'
  if (status === 'CANCELLED' || status === 'TIMED_OUT') return 'warning'
  if (status === 'RUNNING' || status === 'PENDING') return 'info'
  return 'neutral'
}

function nodeTypeTone(nodeType: string): StatusTone {
  if (nodeType.includes('AGENT')) return 'ai'
  if (nodeType.includes('GATE')) return 'warning'
  return 'info'
}

function shortNodeType(nodeType: string): string {
  if (nodeType.includes('AGENT')) return 'AI'
  if (nodeType.includes('TOOL')) return 'TOOL'
  if (nodeType.includes('GATE')) return 'GATE'
  if (nodeType.includes('PARALLEL')) return 'PARALLEL'
  return nodeType
}

let detailSeq = 0

function stopPolling(): void {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

function ensurePolling(runId: string, status: string): void {
  stopPolling()
  if (!isWorkflowActiveStatus(status)) return
  pollTimer = window.setInterval(() => {
    void pollSelected(runId)
  }, 1500)
}

async function pollSelected(runId: string): Promise<void> {
  if (selectedId.value !== runId) {
    stopPolling()
    return
  }
  const seq = detailSeq
  try {
    const next = await getWorkflowRun(runId)
    if (seq !== detailSeq || selectedId.value !== runId) {
      return
    }
    detail.value = next
    const idx = runs.value.findIndex((r) => r.workflowRunId === runId)
    if (idx >= 0) {
      runs.value[idx] = next.run
    }
    if (!isWorkflowActiveStatus(next.run.status)) {
      stopPolling()
    }
  } catch {
    if (seq === detailSeq) {
      stopPolling()
    }
  }
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [nextDefinitions, nextRuns] = await Promise.all([
      listWorkflowDefinitions(),
      listWorkflowRuns({
        status: statusFilter.value || undefined,
        workflowName: nameFilter.value || undefined,
      }),
    ])
    definitions.value = nextDefinitions
    runs.value = nextRuns
    if (selectedId.value && !nextRuns.some((r) => r.workflowRunId === selectedId.value)) {
      detailSeq += 1
      selectedId.value = ''
      detail.value = null
      stopPolling()
    } else if (detail.value && selectedId.value === detail.value.run.workflowRunId) {
      const latestRow = nextRuns.find((r) => r.workflowRunId === selectedId.value)
      const activeStatus = latestRow?.status ?? detail.value.run.status
      if (isWorkflowActiveStatus(activeStatus)) {
        ensurePolling(selectedId.value, activeStatus)
      }
    }
  } catch (caught) {
    error.value = normalizeError(caught)
    reportError(error.value)
  } finally {
    loading.value = false
  }
}

async function selectRun(runId: string): Promise<void> {
  const seq = ++detailSeq
  selectedId.value = runId
  detailLoading.value = true
  detailError.value = null
  stopPolling()
  try {
    const next = await getWorkflowRun(runId)
    if (seq !== detailSeq || selectedId.value !== runId) {
      return
    }
    detail.value = next
    selectedNodeId.value = next.nodeExecutions[0]?.executionId ?? ''
    ensurePolling(runId, next.run.status)
  } catch (caught) {
    if (seq !== detailSeq) return
    detail.value = null
    detailError.value = normalizeError(caught)
    stopPolling()
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
    }
  }
}

function openStart(name: string): void {
  startTargetName.value = name
  startDrawerOpen.value = true
}

function handleStarted(startedDetail: WorkflowRunDetailView): void {
  detailSeq += 1
  startDrawerOpen.value = false
  detail.value = startedDetail
  selectedId.value = startedDetail.run.workflowRunId
  selectedNodeId.value = startedDetail.nodeExecutions[0]?.executionId ?? ''
  runs.value = [
    startedDetail.run,
    ...runs.value.filter((r) => r.workflowRunId !== startedDetail.run.workflowRunId),
  ]
  ensurePolling(startedDetail.run.workflowRunId, startedDetail.run.status)
}

function handleRegistered(): void {
  registerDrawerOpen.value = false
  void load()
}

async function confirmCancel(): Promise<void> {
  if (!detail.value) return
  cancelConfirmOpen.value = false
  actionLoading.value = true
  try {
    const updated = await cancelWorkflowRun(detail.value.run.workflowRunId)
    detail.value = updated
    stopPolling()
    pushToast(t('工作流已取消'), 'success')
    void load()
  } catch (caught) {
    reportError(normalizeError(caught))
  } finally {
    actionLoading.value = false
  }
}

async function handleResume(): Promise<void> {
  if (!detail.value) return
  actionLoading.value = true
  try {
    const updated = await resumeWorkflowRun(detail.value.run.workflowRunId)
    detailSeq += 1
    detail.value = updated
    selectedId.value = updated.run.workflowRunId
    selectedNodeId.value = updated.nodeExecutions[0]?.executionId ?? ''
    runs.value = [
      updated.run,
      ...runs.value.filter((r) => r.workflowRunId !== updated.run.workflowRunId),
    ]
    pushToast(t('工作流已从断点恢复执行'), 'success')
    ensurePolling(updated.run.workflowRunId, updated.run.status)
  } catch (caught) {
    reportError(normalizeError(caught))
  } finally {
    actionLoading.value = false
  }
}

onMounted(() => {
  void load()
})

onBeforeUnmount(() => {
  detailSeq += 1
  stopPolling()
})

watch(refreshTick, () => {
  detailSeq += 1
  stopPolling()
  detail.value = null
  selectedId.value = ''
  void load()
})
</script>

<template>
  <div class="page-shell page-stack workflows-page">
    <PageHeader
      eyebrow="Workflows"
      :title="t('确定性工作流')"
      :description="t('编排内置与自定义测开流水线：一键启动、实时观察 DAG 节点、取消或断点续跑。')"
    >
      <template #actions>
        <UiButton variant="secondary" size="sm" @click="load">
          <AppIcon name="refresh" size="14" />
          {{ t('刷新') }}
        </UiButton>
        <UiButton variant="primary" size="sm" @click="registerDrawerOpen = true">
          <AppIcon name="plus" size="14" />
          {{ t('注册工作流') }}
        </UiButton>
      </template>
    </PageHeader>

    <ErrorState
      v-if="error"
      :title="t('工作流加载失败')"
      :error="error"
      :retry-label="t('刷新')"
      @retry="load"
    />
    <div v-else-if="loading && definitions.length === 0" class="panel panel__body page-stack">
      <SkeletonBlock height="20px" width="40%" />
      <SkeletonBlock height="80px" />
    </div>
    <template v-else>
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('已注册工作流定义') }}</h2>
            <span class="panel__meta">{{ t('共 {count} 条（支持直接运行或注册自定义 YAML）', { count: definitions.length }) }}</span>
          </div>
        </header>
        <div v-if="definitions.length === 0" class="panel__body">
          <EmptyState
            icon="play"
            :title="t('暂无已注册工作流')"
            :description="t('点击右上角「注册工作流」快速导入内置测开流水线。')"
          />
        </div>
        <div v-else class="def-grid">
          <article v-for="def in definitions" :key="def.id" class="def-card">
            <div class="def-card__top">
              <strong class="def-card__name">{{ def.name }}</strong>
              <StatusChip
                :label="def.builtin ? t('内置') : t('自定义')"
                :tone="def.builtin ? 'accent' : 'neutral'"
              />
            </div>
            <div class="def-card__meta mono">
              <span>v{{ def.version }}</span>
              <span>·</span>
              <span>{{ t('入口') }} {{ def.entryNode || '—' }}</span>
            </div>
            <div class="def-card__actions">
              <UiButton variant="primary" size="sm" @click="openStart(def.name)">
                <AppIcon name="play" size="13" />
                {{ t('运行') }}
              </UiButton>
            </div>
          </article>
        </div>
      </section>

      <div class="wf-split">
        <section class="panel">
          <header class="panel__head wf-runs-head">
            <div class="panel__title-group">
              <h2 class="panel__title">{{ t('运行历史') }}</h2>
              <span class="panel__meta tabular">{{ runs.length }}</span>
            </div>
            <div class="wf-filters">
              <select v-model="nameFilter" class="select wf-filter-select" @change="load">
                <option value="">{{ t('全部工作流') }}</option>
                <option v-for="def in definitions" :key="def.id" :value="def.name">
                  {{ def.name }}
                </option>
              </select>
              <select v-model="statusFilter" class="select wf-filter-select" @change="load">
                <option value="">{{ t('全部状态') }}</option>
                <option value="RUNNING">RUNNING</option>
                <option value="SUCCEEDED">SUCCEEDED</option>
                <option value="FAILED">FAILED</option>
                <option value="CANCELLED">CANCELLED</option>
                <option value="TIMED_OUT">TIMED_OUT</option>
              </select>
            </div>
          </header>

          <div v-if="runs.length === 0" class="panel__body">
            <EmptyState
              icon="clock"
              :title="t('尚无运行记录')"
              :description="t('从上方选择任意工作流点击「运行」即可立即发起测试。')"
            />
          </div>
          <ul v-else class="run-list">
            <li v-for="run in runs" :key="run.workflowRunId">
              <button
                type="button"
                class="run-row"
                :class="{ 'is-selected': selectedId === run.workflowRunId }"
                @click="selectRun(run.workflowRunId)"
              >
                <div class="run-row__top">
                  <span class="run-row__name">{{ run.workflowName }}</span>
                  <StatusChip :label="run.status" :tone="tone(run.status)" />
                </div>
                <div class="run-row__meta mono tabular">
                  <span>{{ run.workflowRunId }}</span>
                  <span>{{ formatDateTime(run.startedAt) }}</span>
                </div>
              </button>
            </li>
          </ul>
        </section>

        <section class="panel wf-detail">
          <header class="panel__head">
            <div class="panel__title-group">
              <h2 class="panel__title">{{ t('执行链路与节点详情') }}</h2>
              <span v-if="detail" class="panel__meta mono">
                {{ detail.run.workflowRunId }} · trace {{ detail.run.traceId || '—' }}
              </span>
            </div>
            <div v-if="detail" class="button-row">
              <UiButton
                v-if="isWorkflowActiveStatus(detail.run.status)"
                variant="danger"
                size="sm"
                :loading="actionLoading"
                @click="cancelConfirmOpen = true"
              >
                {{ t('取消运行') }}
              </UiButton>
              <UiButton
                v-if="canResumeWorkflowStatus(detail.run.status)"
                variant="primary"
                size="sm"
                :loading="actionLoading"
                @click="handleResume"
              >
                {{ t('断点续跑') }}
              </UiButton>
            </div>
          </header>

          <div v-if="detailLoading" class="panel__body page-stack">
            <SkeletonBlock height="64px" />
            <SkeletonBlock height="140px" />
          </div>
          <ErrorState
            v-else-if="detailError"
            :title="t('运行详情加载失败')"
            :error="detailError"
            :retry-label="t('重试')"
            @retry="selectedId && selectRun(selectedId)"
          />
          <div v-else-if="!detail" class="panel__body">
            <EmptyState
              icon="play"
              :title="t('请选择一条运行记录')"
              :description="t('点击左侧历史运行可查看可视化 DAG 节点状态条、结构化输出与子运行审计。')"
            />
          </div>
          <div v-else class="panel__body page-stack">
            <div class="wf-summary-strip">
              <div class="wf-metric">
                <span class="wf-metric__label">{{ t('终态') }}</span>
                <StatusChip :label="detail.run.status" :tone="tone(detail.run.status)" />
              </div>
              <div class="wf-metric">
                <span class="wf-metric__label">{{ t('Token 消耗') }}</span>
                <strong class="mono tabular">
                  {{ detail.run.promptTokens + detail.run.completionTokens }}
                </strong>
              </div>
              <div class="wf-metric">
                <span class="wf-metric__label">{{ t('续跑次数') }}</span>
                <strong class="mono tabular">{{ detail.run.resumeCount }}</strong>
              </div>
              <div class="wf-metric">
                <span class="wf-metric__label">{{ t('作用域') }}</span>
                <span class="mono">{{ detail.run.projectId }} / {{ detail.run.env }}</span>
              </div>
            </div>

            <div
              v-if="detail.run.stopReason"
              class="inline-alert inline-alert--warning"
            >
              <span>{{ t('停止原因：') }}{{ detail.run.stopReason }}</span>
            </div>

            <div class="stepper-section">
              <div class="form-label">
                <span>{{ t('DAG 节点流水线（蓝 = 确定性工具 · 紫 = AI 推理 · 琥珀 = 门禁）') }}</span>
                <span class="mono tabular">{{ detail.nodeExecutions.length }} {{ t('步') }}</span>
              </div>
              <div class="pipeline-stepper">
                <button
                  v-for="node in detail.nodeExecutions"
                  :key="node.executionId"
                  type="button"
                  class="step-node"
                  :class="{
                    'is-selected': selectedNode?.executionId === node.executionId,
                    'step-node--ai': node.nodeType.includes('AGENT'),
                  }"
                  @click="selectedNodeId = node.executionId"
                >
                  <div class="step-node__head">
                    <StatusChip :label="shortNodeType(node.nodeType)" :tone="nodeTypeTone(node.nodeType)" />
                    <StatusChip :label="node.status" :tone="tone(node.status)" />
                  </div>
                  <div class="step-node__id mono truncate">{{ node.nodeId }}</div>
                  <div class="step-node__foot mono tabular">
                    <span>#{{ node.attempt }}</span>
                    <span>{{ node.durationMs }}ms</span>
                  </div>
                </button>
              </div>
            </div>

            <div v-if="selectedNode" class="trace-block">
              <div class="trace-block__head">
                <div class="trace-block__title">
                  <StatusChip :label="selectedNode.nodeType" :tone="nodeTypeTone(selectedNode.nodeType)" />
                  <strong class="mono">{{ selectedNode.nodeId }}</strong>
                </div>
                <div v-if="selectedNode.childRunId" class="button-row">
                  <RouterLink
                    :to="{ path: '/operations', query: { runId: selectedNode.childRunId } }"
                    class="btn btn--secondary btn--sm"
                  >
                    {{ t('运行详情') }}
                  </RouterLink>
                  <RouterLink
                    :to="{ path: '/audit', query: { runId: selectedNode.childRunId } }"
                    class="btn btn--secondary btn--sm"
                  >
                    {{ t('审计轨迹') }}
                  </RouterLink>
                </div>
              </div>
              <div v-if="selectedNode.errorMessage" class="inline-alert inline-alert--danger">
                <span>{{ selectedNode.errorMessage }}</span>
              </div>
              <UiCodeBlock
                v-if="selectedNode.outputJson"
                :code="selectedNode.outputJson"
                :label="`${selectedNode.nodeId} · outputJson`"
                :format-json="true"
              />
            </div>

            <UiCodeBlock
              v-if="detail.run.outputJson"
              :code="detail.run.outputJson"
              :label="t('工作流汇总输出 (outputJson)')"
              :format-json="true"
            />
          </div>
        </section>
      </div>
    </template>

    <WorkflowStartDrawer
      :open="startDrawerOpen"
      :workflow-name="startTargetName"
      @close="startDrawerOpen = false"
      @started="handleStarted"
    />

    <WorkflowRegisterDrawer
      :open="registerDrawerOpen"
      @close="registerDrawerOpen = false"
      @registered="handleRegistered"
    />

    <ConfirmDialog
      :open="cancelConfirmOpen"
      :title="t('确认取消工作流运行？')"
      :description="t('取消后正在执行的节点将被中断，后续可通过「断点续跑」恢复执行。')"
      :confirm-label="t('确认取消')"
      danger
      @cancel="cancelConfirmOpen = false"
      @confirm="confirmCancel"
    />
  </div>
</template>

<style scoped>
.def-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: var(--space-3);
  padding: var(--space-4);
}

.def-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.def-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.def-card__name {
  color: var(--qos-text-primary);
  font-size: var(--fs-14);
  font-weight: 600;
}

.def-card__meta {
  display: flex;
  gap: 6px;
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.def-card__actions {
  display: flex;
  justify-content: flex-end;
  padding-top: var(--space-1);
}

.wf-split {
  display: grid;
  grid-template-columns: minmax(280px, 360px) minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
}

.wf-runs-head {
  flex-wrap: wrap;
}

.wf-filters {
  display: flex;
  gap: var(--space-2);
}

.wf-filter-select {
  width: auto;
  height: 30px;
  font-size: var(--fs-12);
}

.run-list {
  display: flex;
  flex-direction: column;
}

.run-row {
  display: flex;
  width: 100%;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--qos-border-subtle);
  background: transparent;
  color: var(--qos-text-primary);
  cursor: pointer;
  text-align: left;
  transition: background-color var(--duration-fast) var(--ease-out);
}

.run-row:hover {
  background: var(--qos-surface-hover);
}

.run-row.is-selected {
  background: var(--qos-brand-soft);
}

.run-row__top,
.run-row__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.run-row__name {
  font-size: var(--fs-13);
  font-weight: 600;
}

.run-row__meta {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.wf-summary-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--space-3);
}

.wf-metric {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-3);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-2);
}

.wf-metric__label {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.stepper-section {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.pipeline-stepper {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(175px, 1fr));
  gap: var(--space-2);
}

.step-node {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-2);
  color: var(--qos-text-primary);
  cursor: pointer;
  text-align: left;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out);
}

.step-node--ai {
  border-color: var(--qos-signal-ai-border);
}

.step-node.is-selected {
  border-color: var(--qos-brand);
  background: var(--qos-brand-soft);
}

.step-node__head,
.step-node__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-1);
}

.step-node__id {
  font-size: var(--fs-13);
  font-weight: 600;
}

.step-node__foot {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.trace-block {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.trace-block__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.trace-block__title {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
}

@media (max-width: 1023px) {
  .wf-split {
    grid-template-columns: 1fr;
  }

  .wf-summary-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
