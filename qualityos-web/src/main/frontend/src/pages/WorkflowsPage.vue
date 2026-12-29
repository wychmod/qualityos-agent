<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  getWorkflowRun,
  listWorkflowDefinitions,
  listWorkflowRuns,
  type WorkflowDefinitionView,
  type WorkflowNodeExecutionView,
  type WorkflowRunDetailView,
  type WorkflowRunView,
} from '../api/workflows'
import { refreshTick } from '../composables/useRefreshSignal'
import { reportError } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'

type StatusTone = 'success' | 'failure' | 'warning' | 'neutral' | 'accent'

const definitions = ref<WorkflowDefinitionView[]>([])
const runs = ref<WorkflowRunView[]>([])
const detail = ref<WorkflowRunDetailView | null>(null)
const selectedId = ref('')
const loading = ref(false)
const detailLoading = ref(false)
const error = ref<ApiError | null>(null)
const detailError = ref<ApiError | null>(null)

function tone(status: string): StatusTone {
  if (status === 'SUCCEEDED') return 'success'
  if (status === 'FAILED' || status === 'BUDGET_EXCEEDED') return 'failure'
  if (status === 'CANCELLED' || status === 'TIMED_OUT') return 'warning'
  if (status === 'RUNNING' || status === 'PENDING') return 'accent'
  return 'neutral'
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [nextDefinitions, nextRuns] = await Promise.all([
      listWorkflowDefinitions(),
      listWorkflowRuns(),
    ])
    definitions.value = nextDefinitions
    runs.value = nextRuns
  } catch (caught) {
    error.value = normalizeError(caught)
    reportError(error.value)
  } finally {
    loading.value = false
  }
}

async function selectRun(runId: string): Promise<void> {
  selectedId.value = runId
  detailLoading.value = true
  detailError.value = null
  try {
    detail.value = await getWorkflowRun(runId)
  } catch (caught) {
    detail.value = null
    detailError.value = normalizeError(caught)
  } finally {
    detailLoading.value = false
  }
}

function childLink(node: WorkflowNodeExecutionView): string {
  return node.childRunId ?? ''
}

function retryDetail(): void {
  if (selectedId.value) {
    void selectRun(selectedId.value)
  }
}

onMounted(() => {
  void load()
})

watch(refreshTick, () => {
  void load()
})
</script>

<template>
  <div class="page-shell page-stack workflows-page">
    <PageHeader
      eyebrow="Workflows"
      :title="t('工作流')"
      :description="t('查看已注册的工作流定义与运行记录。本页只读，不会启动、取消或续跑。')"
    />

    <ErrorState
      v-if="error"
      :title="t('工作流加载失败')"
      :error="error"
      :retry-label="t('刷新')"
      @retry="load"
    />
    <div v-else-if="loading" class="panel panel__body workflows-loading" :aria-label="t('工作流加载中')">
      <SkeletonBlock height="18px" />
      <SkeletonBlock height="18px" width="72%" />
      <SkeletonBlock height="18px" width="48%" />
    </div>
    <template v-else>
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('定义') }}</h2>
            <span class="panel__meta">{{ definitions.length }}</span>
          </div>
        </header>
        <EmptyState
          v-if="definitions.length === 0"
          icon="play"
          :title="t('还没有工作流定义')"
        />
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th>{{ t('名称') }}</th>
                <th>{{ t('版本') }}</th>
                <th>{{ t('入口') }}</th>
                <th>{{ t('内置') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in definitions" :key="item.id">
                <td class="mono">{{ item.name }}</td>
                <td>{{ item.version }}</td>
                <td class="mono">{{ item.entryNode || '—' }}</td>
                <td>{{ item.builtin ? t('内置') : t('自定义') }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('运行') }}</h2>
            <span class="panel__meta">{{ runs.length }}</span>
          </div>
        </header>
        <EmptyState v-if="runs.length === 0" icon="play" :title="t('还没有工作流运行')" />
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th>{{ t('名称') }}</th>
                <th>{{ t('状态') }}</th>
                <th>runId</th>
                <th>{{ t('创建时间') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="run in runs" :key="run.workflowRunId">
                <td class="mono">{{ run.workflowName }}</td>
                <td>
                  <StatusChip :label="run.status" :tone="tone(run.status)" />
                </td>
                <td>
                  <button
                    type="button"
                    class="linkish"
                    :aria-pressed="selectedId === run.workflowRunId"
                    @click="selectRun(run.workflowRunId)"
                  >
                    {{ run.workflowRunId }}
                  </button>
                </td>
                <td>{{ formatDateTime(run.startedAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('节点执行') }}</h2>
            <span class="panel__meta">{{ t('选择一次运行查看节点。') }}</span>
          </div>
        </header>
        <div v-if="detailLoading" class="panel__body">
          <SkeletonBlock height="18px" />
        </div>
        <ErrorState
          v-else-if="detailError"
          :title="t('工作流加载失败')"
          :error="detailError"
          :retry-label="t('刷新')"
          @retry="retryDetail"
        />
        <EmptyState
          v-else-if="!detail"
          icon="play"
          :title="t('选择一次运行查看节点。')"
        />
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th>{{ t('名称') }}</th>
                <th>{{ t('状态') }}</th>
                <th>{{ t('尝试') }}</th>
                <th>{{ t('耗时') }}</th>
                <th>{{ t('子运行') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="node in detail.nodeExecutions" :key="node.executionId">
                <td class="mono">{{ node.nodeId }}</td>
                <td>
                  <StatusChip :label="node.status" :tone="tone(node.status)" />
                </td>
                <td>{{ node.attempt }}</td>
                <td>{{ node.durationMs }}</td>
                <td>
                  <RouterLink
                    v-if="childLink(node)"
                    :to="{ name: 'operations', query: { runId: node.childRunId } }"
                  >
                    {{ node.childRunId }}
                  </RouterLink>
                  <span v-else>—</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.workflows-page {
  animation: page-in var(--duration-base) var(--ease-out);
}

@keyframes page-in {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
}

.workflows-loading {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.table-wrap {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-12);
}

.data-table th,
.data-table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border-subtle);
  text-align: left;
  vertical-align: top;
}

.data-table th {
  color: var(--text-faint);
  font-size: 10px;
  font-weight: 550;
  letter-spacing: 0.06em;
}

.mono {
  font-family: var(--font-mono);
}

.linkish {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  cursor: pointer;
}

a {
  color: var(--accent);
}
</style>
