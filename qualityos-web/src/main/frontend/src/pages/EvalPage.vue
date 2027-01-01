<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import EvalImportDrawer from '../components/EvalImportDrawer.vue'
import EvalStartDrawer from '../components/EvalStartDrawer.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import UiButton from '../components/UiButton.vue'
import UiCodeBlock from '../components/UiCodeBlock.vue'
import UiDrawer from '../components/UiDrawer.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  getEvalDatasetDetail,
  getEvalRunDetail,
  listEvalDatasets,
  listEvalRuns,
  type EvalCaseResultView,
  type EvalDatasetDetailView,
  type EvalDatasetView,
  type EvalRunDetailView,
  type EvalRunView,
} from '../api/evals'
import { refreshTick } from '../composables/useRefreshSignal'
import { reportError } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'
import {
  formatPassRateDelta,
  formatTokenDelta,
  translateGateReason,
} from '../utils/qaConsole'

interface JudgeCriterion {
  name: string
  weight: number
  score: number
  reason: string
}

interface ParsedJudgeDetails {
  overallScore: number
  criteria: JudgeCriterion[]
  deductions: string[]
  summary: string
}

const datasets = ref<EvalDatasetView[]>([])
const runs = ref<EvalRunView[]>([])
const selectedDataset = ref<EvalDatasetDetailView | null>(null)
const selectedRun = ref<EvalRunDetailView | null>(null)
const expandedResultId = ref('')
const datasetDrawerOpen = ref(false)
const importDrawerOpen = ref(false)
const startDrawerOpen = ref(false)

const loading = ref(false)
const detailLoading = ref(false)
const error = ref<ApiError | null>(null)

const baselineRun = computed<EvalRunView | null>(() => {
  const baseId = selectedRun.value?.run.baselineEvalRunId
  if (!baseId) return null
  return runs.value.find((r) => r.evalRunId === baseId) ?? null
})

const passRateDelta = computed(() =>
  selectedRun.value
    ? formatPassRateDelta(selectedRun.value.run.passRate, baselineRun.value?.passRate ?? null)
    : '',
)

const tokenDelta = computed(() =>
  selectedRun.value
    ? formatTokenDelta(selectedRun.value.run.avgTokens, baselineRun.value?.avgTokens ?? null)
    : '',
)

function parseJudgeDetails(raw: string | null): ParsedJudgeDetails | null {
  if (!raw) return null
  try {
    const parsed = JSON.parse(raw) as Partial<ParsedJudgeDetails>
    if (!Array.isArray(parsed.criteria)) return null
    return {
      overallScore: typeof parsed.overallScore === 'number' ? parsed.overallScore : 0,
      criteria: parsed.criteria,
      deductions: Array.isArray(parsed.deductions) ? parsed.deductions : [],
      summary: typeof parsed.summary === 'string' ? parsed.summary : '',
    }
  } catch {
    return null
  }
}

function judgeTone(status: string): 'ai' | 'failure' | 'neutral' {
  if (status === 'SCORED') return 'ai'
  if (status === 'JUDGE_ERROR') return 'failure'
  return 'neutral'
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [nextDatasets, nextRuns] = await Promise.all([listEvalDatasets(), listEvalRuns()])
    datasets.value = nextDatasets
    runs.value = nextRuns
    if (nextRuns.length > 0 && !selectedRun.value) {
      await selectRun(nextRuns[0].evalRunId)
    } else if (
      selectedRun.value &&
      !nextRuns.some((r) => r.evalRunId === selectedRun.value?.run.evalRunId)
    ) {
      selectedRun.value = null
    }
  } catch (caught) {
    error.value = normalizeError(caught)
    reportError(error.value)
  } finally {
    loading.value = false
  }
}

let detailSeq = 0
let datasetSeq = 0

async function openDatasetDetail(datasetId: string): Promise<void> {
  const seq = ++datasetSeq
  try {
    const next = await getEvalDatasetDetail(datasetId)
    if (seq !== datasetSeq) return
    selectedDataset.value = next
    datasetDrawerOpen.value = true
  } catch (caught) {
    if (seq === datasetSeq) {
      reportError(normalizeError(caught))
    }
  }
}

async function selectRun(evalRunId: string): Promise<void> {
  const seq = ++detailSeq
  detailLoading.value = true
  try {
    const next = await getEvalRunDetail(evalRunId)
    if (seq !== detailSeq) return
    selectedRun.value = next
    expandedResultId.value = ''
  } catch (caught) {
    if (seq === detailSeq) {
      reportError(normalizeError(caught))
    }
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
    }
  }
}

function toggleResult(result: EvalCaseResultView): void {
  expandedResultId.value = expandedResultId.value === result.resultId ? '' : result.resultId
}

function handleImported(): void {
  importDrawerOpen.value = false
  void load()
}

function handleEvalCompleted(detail: EvalRunDetailView): void {
  detailSeq += 1
  startDrawerOpen.value = false
  selectedRun.value = detail
  runs.value = [detail.run, ...runs.value.filter((r) => r.evalRunId !== detail.run.evalRunId)]
}

onMounted(() => {
  void load()
})

watch(refreshTick, () => {
  detailSeq += 1
  datasetSeq += 1
  selectedRun.value = null
  selectedDataset.value = null
  datasetDrawerOpen.value = false
  void load()
})
</script>

<template>
  <div class="page-shell page-stack eval-page">
    <PageHeader
      eyebrow="Evaluations & Regression Gate"
      :title="t('评测中心')"
      :description="t('沉淀黄金评测集、执行确定性审计与 LLM 裁判双轨打分，并对照基线执行回归门禁。')"
    >
      <template #actions>
        <UiButton variant="secondary" size="sm" @click="importDrawerOpen = true">
          <AppIcon name="upload" size="14" />
          {{ t('导入评测集') }}
        </UiButton>
        <UiButton
          variant="primary"
          size="sm"
          :disabled="datasets.length === 0"
          @click="startDrawerOpen = true"
        >
          <AppIcon name="play" size="14" />
          {{ t('发起评测') }}
        </UiButton>
      </template>
    </PageHeader>

    <ErrorState
      v-if="error"
      :title="t('评测中心加载失败')"
      :error="error"
      :retry-label="t('重试')"
      @retry="load"
    />
    <div v-else-if="loading && datasets.length === 0 && runs.length === 0" class="panel panel__body page-stack">
      <SkeletonBlock height="24px" width="38%" />
      <SkeletonBlock height="100px" />
    </div>
    <template v-else>
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('黄金评测集') }}</h2>
            <span class="panel__meta tabular">{{ datasets.length }} {{ t('个评测集') }}</span>
          </div>
        </header>
        <div v-if="datasets.length === 0" class="panel__body">
          <EmptyState
            icon="eval"
            :title="t('尚未导入黄金评测集')"
            :description="t('点击右上角「导入评测集」，可一键填充登录风控示例题库快速体验回归门禁。')"
          />
        </div>
        <div v-else class="dataset-strip">
          <article v-for="ds in datasets" :key="ds.datasetId" class="dataset-card">
            <div class="dataset-card__top">
              <strong>{{ ds.name }}</strong>
              <StatusChip :label="ds.taskType" tone="ai" />
            </div>
            <div class="dataset-card__meta mono">
              <span>v{{ ds.version }}</span>
              <span>·</span>
              <span>{{ ds.datasetId }}</span>
            </div>
            <p v-if="ds.description" class="dataset-card__desc">{{ ds.description }}</p>
            <div class="button-row">
              <UiButton variant="secondary" size="sm" @click="openDatasetDetail(ds.datasetId)">
                {{ t('查看题目') }}
              </UiButton>
              <UiButton
                variant="primary"
                size="sm"
                @click="
                  selectedDataset = { dataset: ds, cases: [] };
                  startDrawerOpen = true
                "
              >
                {{ t('运行评测') }}
              </UiButton>
            </div>
          </article>
        </div>
      </section>

      <div class="eval-split">
        <section class="panel">
          <header class="panel__head">
            <div class="panel__title-group">
              <h2 class="panel__title">{{ t('历史评测运行') }}</h2>
              <span class="panel__meta tabular">{{ runs.length }}</span>
            </div>
          </header>
          <div v-if="runs.length === 0" class="panel__body">
            <EmptyState
              icon="clock"
              :title="t('暂无评测记录')"
              :description="t('选择评测集后点击「发起评测」即可生成首份基线成绩。')"
            />
          </div>
          <ul v-else class="eval-run-list">
            <li v-for="run in runs" :key="run.evalRunId">
              <button
                type="button"
                class="eval-run-row"
                :class="{ 'is-selected': selectedRun?.run.evalRunId === run.evalRunId }"
                @click="selectRun(run.evalRunId)"
              >
                <div class="eval-run-row__top">
                  <span class="mono">{{ run.targetName }}</span>
                  <StatusChip
                    :label="run.gateStatus"
                    :tone="run.gateStatus === 'GATE_PASSED' ? 'success' : 'failure'"
                  />
                </div>
                <div class="eval-run-row__meta mono tabular">
                  <span>{{ (run.passRate * 100).toFixed(1) }}% ({{ run.passedCases }}/{{ run.totalCases }})</span>
                  <span>{{ formatDateTime(run.startedAt) }}</span>
                </div>
              </button>
            </li>
          </ul>
        </section>

        <section class="panel">
          <header class="panel__head">
            <div class="panel__title-group">
              <h2 class="panel__title">{{ t('门禁裁决与逐题打分') }}</h2>
              <span v-if="selectedRun" class="panel__meta mono">
                {{ selectedRun.run.evalRunId }} · {{ selectedRun.run.targetType }}:{{ selectedRun.run.targetName }}
              </span>
            </div>
          </header>

          <div v-if="detailLoading" class="panel__body page-stack">
            <SkeletonBlock height="72px" />
            <SkeletonBlock height="140px" />
          </div>
          <div v-else-if="!selectedRun" class="panel__body">
            <EmptyState
              icon="eval"
              :title="t('选择一条评测运行查看详情')"
              :description="t('此处将展示门禁裁决横幅、基线对比 KPI 与逐题确定性/裁判得分拆解。')"
            />
          </div>
          <div v-else class="panel__body page-stack">
            <div
              class="gate-banner"
              :class="
                selectedRun.run.gateStatus === 'GATE_PASSED'
                  ? 'gate-banner--pass'
                  : 'gate-banner--fail'
              "
            >
              <div class="gate-banner__main">
                <StatusChip
                  :label="selectedRun.run.gateStatus"
                  :tone="selectedRun.run.gateStatus === 'GATE_PASSED' ? 'success' : 'failure'"
                />
                <div>
                  <strong class="gate-banner__title">
                    {{
                      selectedRun.run.gateStatus === 'GATE_PASSED'
                        ? t('回归门禁通过，允许发布或合并')
                        : t('回归门禁阻断，检测到退化或安全红线违规')
                    }}
                  </strong>
                  <p class="gate-banner__sub mono">
                    {{
                      selectedRun.run.baselineEvalRunId
                        ? t('对比基线：{id}', { id: selectedRun.run.baselineEvalRunId })
                        : t('无历史基线（仅校验禁调工具红线）')
                    }}
                  </p>
                </div>
              </div>
              <div v-if="selectedRun.run.gateReasons.length > 0" class="button-row">
                <StatusChip
                  v-for="reason in selectedRun.run.gateReasons"
                  :key="reason"
                  :label="translateGateReason(reason)"
                  tone="failure"
                />
              </div>
            </div>

            <div class="kpi-grid">
              <article class="kpi-card">
                <div class="kpi-card__top">
                  <span class="kpi-card__label">{{ t('通过率') }}</span>
                  <StatusChip v-if="passRateDelta" :label="passRateDelta" tone="info" />
                </div>
                <strong class="kpi-card__value mono tabular">
                  {{ (selectedRun.run.passRate * 100).toFixed(1) }}%
                </strong>
                <span class="kpi-card__sub tabular">
                  {{ selectedRun.run.passedCases }} / {{ selectedRun.run.totalCases }} {{ t('题通过') }}
                </span>
              </article>

              <article class="kpi-card">
                <div class="kpi-card__top">
                  <span class="kpi-card__label">{{ t('综合平均分') }}</span>
                  <StatusChip label="SCORE" tone="ai" />
                </div>
                <strong class="kpi-card__value mono tabular">
                  {{ selectedRun.run.avgScore.toFixed(2) }}
                </strong>
                <span class="kpi-card__sub">{{ t('确定性 + 裁判综合') }}</span>
              </article>

              <article class="kpi-card">
                <div class="kpi-card__top">
                  <span class="kpi-card__label">{{ t('平均 Token') }}</span>
                  <StatusChip v-if="tokenDelta" :label="tokenDelta" tone="neutral" />
                </div>
                <strong class="kpi-card__value mono tabular">
                  {{ Math.round(selectedRun.run.avgTokens) }}
                </strong>
                <span class="kpi-card__sub">{{ t('红线增幅 ≤ +30%') }}</span>
              </article>

              <article class="kpi-card">
                <div class="kpi-card__top">
                  <span class="kpi-card__label">{{ t('禁调工具违规') }}</span>
                  <StatusChip
                    :label="selectedRun.run.forbiddenToolCount === 0 ? t('安全') : t('越权')"
                    :tone="selectedRun.run.forbiddenToolCount === 0 ? 'success' : 'failure'"
                  />
                </div>
                <strong class="kpi-card__value mono tabular">
                  {{ selectedRun.run.forbiddenToolCount }}
                </strong>
                <span class="kpi-card__sub">{{ t('零容忍安全红线') }}</span>
              </article>
            </div>

            <div class="table-wrap">
              <table class="data-table">
                <thead>
                  <tr>
                    <th>{{ t('题目') }}</th>
                    <th>{{ t('结果') }}</th>
                    <th>{{ t('Schema') }}</th>
                    <th>{{ t('裁判') }}</th>
                    <th class="num">{{ t('最终分') }}</th>
                    <th class="num">{{ t('Token') }}</th>
                    <th class="num">{{ t('耗时') }}</th>
                  </tr>
                </thead>
                <tbody>
                  <template v-for="res in selectedRun.results" :key="res.resultId">
                    <tr class="clickable-row" @click="toggleResult(res)">
                      <td class="mono">{{ res.caseId }}</td>
                      <td>
                        <StatusChip
                          :label="res.passed ? 'PASS' : 'FAIL'"
                          :tone="res.passed ? 'success' : 'failure'"
                        />
                      </td>
                      <td>
                        <StatusChip
                          :label="res.schemaValid ? 'VALID' : 'INVALID'"
                          :tone="res.schemaValid ? 'success' : 'failure'"
                        />
                      </td>
                      <td>
                        <StatusChip
                          :label="
                            res.judgeStatus === 'SCORED' && res.judgeScore !== null
                              ? `${res.judgeScore.toFixed(2)}`
                              : res.judgeStatus
                          "
                          :tone="judgeTone(res.judgeStatus)"
                        />
                      </td>
                      <td class="num mono tabular">{{ res.finalScore.toFixed(2) }}</td>
                      <td class="num mono tabular">{{ res.totalTokens }}</td>
                      <td class="num mono tabular">{{ res.durationMs }}ms</td>
                    </tr>
                    <tr v-if="expandedResultId === res.resultId" class="detail-row">
                      <td colspan="7">
                        <div class="case-expand">
                          <div class="case-expand__head">
                            <span class="mono">childRunId: {{ res.childRunId }}</span>
                            <RouterLink
                              :to="{ path: '/audit', query: { runId: res.childRunId } }"
                              class="btn btn--secondary btn--sm"
                            >
                              {{ t('查看审计轨迹') }}
                            </RouterLink>
                          </div>

                          <div
                            v-if="res.failureReasons.length > 0"
                            class="inline-alert inline-alert--danger"
                          >
                            <span>{{ t('失败原因：') }}{{ res.failureReasons.join('；') }}</span>
                          </div>

                          <div v-if="res.judgeStatus === 'SKIPPED'" class="inline-alert inline-alert--info">
                            <span>{{ t('本题未调用 LLM 裁判（SKIPPED），未产生额外裁判模型费用。') }}</span>
                          </div>

                          <template v-else-if="parseJudgeDetails(res.judgeDetailsJson)">
                            <div class="judge-box">
                              <div class="judge-box__summary">
                                <strong>{{ t('AI 裁判评价：') }}</strong>
                                <span>{{ parseJudgeDetails(res.judgeDetailsJson)?.summary }}</span>
                              </div>
                              <div
                                v-for="c in parseJudgeDetails(res.judgeDetailsJson)?.criteria"
                                :key="c.name"
                                class="criterion-row"
                              >
                                <div class="criterion-row__head">
                                  <span class="mono">{{ c.name }} (w={{ c.weight }})</span>
                                  <span class="mono tabular">{{ c.score.toFixed(2) }}</span>
                                </div>
                                <div class="score-bar">
                                  <div
                                    class="score-bar__fill"
                                    :style="{ width: `${Math.min(100, Math.max(0, c.score * 100))}%` }"
                                  />
                                </div>
                                <span class="field-help">{{ c.reason }}</span>
                              </div>
                            </div>
                          </template>

                          <UiCodeBlock
                            v-else-if="res.judgeDetailsJson"
                            :code="res.judgeDetailsJson"
                            label="judgeDetailsJson"
                            :format-json="true"
                          />
                        </div>
                      </td>
                    </tr>
                  </template>
                </tbody>
              </table>
            </div>
          </div>
        </section>
      </div>
    </template>

    <UiDrawer
      :open="datasetDrawerOpen"
      width="640px"
      :title="selectedDataset ? selectedDataset.dataset.name : t('评测集题目明细')"
      :subtitle="selectedDataset ? `v${selectedDataset.dataset.version} · ${selectedDataset.dataset.taskType}` : ''"
      @close="datasetDrawerOpen = false"
    >
      <div v-if="selectedDataset" class="page-stack">
        <div
          v-for="item in selectedDataset.cases"
          :key="item.caseId"
          class="case-preview-card"
        >
          <div class="case-preview-card__head">
            <strong class="mono">{{ item.caseKey }}</strong>
            <StatusChip v-if="item.expectedSchema" :label="item.expectedSchema" tone="accent" />
          </div>
          <p class="case-preview-card__prompt">{{ item.prompt }}</p>
          <div class="button-row">
            <span v-for="tool in item.requiredTools" :key="`req:${tool}`" class="chip">
              + {{ tool }}
            </span>
            <span v-for="tool in item.forbiddenTools" :key="`forb:${tool}`" class="chip">
              ! {{ tool }}
            </span>
          </div>
        </div>
      </div>
    </UiDrawer>

    <EvalImportDrawer
      :open="importDrawerOpen"
      @close="importDrawerOpen = false"
      @imported="handleImported"
    />

    <EvalStartDrawer
      :open="startDrawerOpen"
      :datasets="datasets"
      :runs="runs"
      :initial-dataset-id="selectedDataset?.dataset.datasetId"
      @close="startDrawerOpen = false"
      @completed="handleEvalCompleted"
    />
  </div>
</template>

<style scoped>
.dataset-strip {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: var(--space-3);
  padding: var(--space-4);
}

.dataset-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.dataset-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.dataset-card__meta {
  display: flex;
  gap: 6px;
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.dataset-card__desc {
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
}

.eval-split {
  display: grid;
  grid-template-columns: minmax(260px, 340px) minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
}

.eval-run-list {
  display: flex;
  flex-direction: column;
}

.eval-run-row {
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
}

.eval-run-row:hover {
  background: var(--qos-surface-hover);
}

.eval-run-row.is-selected {
  background: var(--qos-brand-soft);
}

.eval-run-row__top,
.eval-run-row__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  font-size: var(--fs-12);
}

.eval-run-row__meta {
  color: var(--qos-text-muted);
}

.gate-banner {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-left-width: 3px;
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.gate-banner--pass {
  border-left-color: var(--qos-signal-pass);
}

.gate-banner--fail {
  border-left-color: var(--qos-signal-fail);
}

.gate-banner__main {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
}

.gate-banner__title {
  display: block;
  font-size: var(--fs-14);
}

.gate-banner__sub {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--space-3);
}

.kpi-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.kpi-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.kpi-card__label {
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
}

.kpi-card__value {
  color: var(--qos-text-primary);
  font-size: var(--fs-24);
  font-weight: 600;
  line-height: var(--lh-32);
}

.kpi-card__sub {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.table-wrap {
  overflow-x: auto;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-13);
}

.data-table th {
  position: sticky;
  z-index: var(--z-sticky);
  top: 0;
  padding: 10px var(--space-3);
  border-bottom: 1px solid var(--qos-border-default);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  font-weight: 500;
  text-align: left;
  white-space: nowrap;
}

.data-table td {
  padding: 10px var(--space-3);
  border-bottom: 1px solid var(--qos-border-subtle);
}

.data-table .num {
  text-align: right;
}

.clickable-row {
  cursor: pointer;
}

.clickable-row:hover {
  background: var(--qos-surface-hover);
}

.detail-row td {
  background: var(--qos-surface-2);
}

.case-expand {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-2) 0;
}

.case-expand__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  font-size: var(--fs-12);
  color: var(--qos-text-secondary);
}

.judge-box {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--qos-signal-ai-border);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-1);
}

.judge-box__summary {
  font-size: var(--fs-13);
}

.criterion-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.criterion-row__head {
  display: flex;
  justify-content: space-between;
  font-size: var(--fs-12);
}

.score-bar {
  height: 6px;
  overflow: hidden;
  border-radius: var(--qos-radius-pill);
  background: var(--qos-surface-2);
}

.score-bar__fill {
  height: 100%;
  border-radius: var(--qos-radius-pill);
  background: var(--qos-signal-ai);
}

.case-preview-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.case-preview-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.case-preview-card__prompt {
  color: var(--qos-text-secondary);
  font-size: var(--fs-13);
}

@media (max-width: 1023px) {
  .eval-split {
    grid-template-columns: 1fr;
  }

  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
