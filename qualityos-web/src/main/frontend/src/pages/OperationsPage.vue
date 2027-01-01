<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter, RouterLink } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import CopyButton from '../components/CopyButton.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import EvidencePreviewModal from '../components/EvidencePreviewModal.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusChip, { type StatusTone } from '../components/StatusChip.vue'
import UiButton from '../components/UiButton.vue'
import UiSegmented from '../components/UiSegmented.vue'
import { normalizeError, type ApiError } from '../api/client'
import { readPanel, type RunPanels } from '../api/operations'
import {
  WEBHOOK_DELIVERY_STATUSES,
  canReplayWebhookStatus,
  listWebhookDeliveries,
  replayWebhookDelivery,
  type WebhookDeliveryView,
} from '../api/webhooks'
import {
  listTestEvidence,
  uploadTestEvidence,
  type TestEvidenceView,
} from '../api/evidence'
import { refreshTick } from '../composables/useRefreshSignal'
import { pushToast, reportError } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'

const route = useRoute()
const router = useRouter()
const activeTab = ref('run')

// Tab 1: Run Details
const input = ref('')
const target = computed(() =>
  typeof route.query.runId === 'string' ? route.query.runId.trim() : '',
)
const sections = ['resume-verification', 'cost', 'work-orders', 'hooks'] as const
type Section = (typeof sections)[number]
const titles: Record<Section, string> = {
  'resume-verification': '恢复校验',
  cost: '模型费用',
  'work-orders': '委派工单',
  hooks: 'Hook 执行',
}
const data = ref<Partial<RunPanels>>({})
const verification = computed(() => data.value['resume-verification'])
const cost = computed(() => data.value.cost)
const failures = reactive<Partial<Record<Section, string>>>({})
let revision = 0

async function loadPanel<K extends Section>(key: K, current: number) {
  delete failures[key]
  delete data.value[key]
  try {
    const result = await readPanel(target.value, key)
    if (current === revision) Object.assign(data.value, { [key]: result })
  } catch (error) {
    if (current !== revision) return
    const issue = normalizeError(error)
    failures[key] = [issue.httpStatus, issue.message, issue.traceId].filter(Boolean).join(' · ')
  }
}

function refreshRunPanels() {
  revision++
  data.value = {}
  if (target.value) sections.forEach((key) => void loadPanel(key, revision))
}

function submitRunQuery() {
  if (!input.value.trim()) return
  if (target.value === input.value.trim()) refreshRunPanels()
  else void router.push({ name: 'operations', query: { runId: input.value.trim() } })
}

// Tab 2: Webhook Deliveries
const webhookRunFilter = ref('')
const webhookStatusFilter = ref('')
const webhooks = ref<WebhookDeliveryView[]>([])
const webhooksLoading = ref(false)
const webhooksError = ref<ApiError | null>(null)
const expandedDeliveryId = ref('')
const replayTarget = ref<WebhookDeliveryView | null>(null)
const replaying = ref(false)

function deliveryTone(status: string): StatusTone {
  if (status === 'DELIVERED' || status === 'SUCCEEDED') return 'success'
  if (status === 'DEAD_LETTER' || status === 'FAILED_SANDBOX') return 'failure'
  if (status === 'DISPATCHING') return 'ai'
  if (status === 'PENDING' || status === 'RETRYING') return 'warning'
  return 'neutral'
}

async function loadWebhooks(): Promise<void> {
  webhooksLoading.value = true
  webhooksError.value = null
  try {
    const res = await listWebhookDeliveries({
      runId: webhookRunFilter.value.trim() || undefined,
      status: webhookStatusFilter.value || undefined,
    })
    webhooks.value = Array.isArray(res) ? res : []
  } catch (caught) {
    webhooksError.value = normalizeError(caught)
    reportError(webhooksError.value)
  } finally {
    webhooksLoading.value = false
  }
}

async function confirmReplay(): Promise<void> {
  if (!replayTarget.value) return
  replaying.value = true
  try {
    await replayWebhookDelivery(replayTarget.value.deliveryId)
    pushToast(t('Webhook 投递已重新触发'), 'success')
    replayTarget.value = null
    await loadWebhooks()
  } catch (caught) {
    reportError(normalizeError(caught))
  } finally {
    replaying.value = false
  }
}

// Tab 3: Test Evidence Archive
const evidenceRunFilter = ref('')
const evidenceBuildFilter = ref('')
const evidences = ref<TestEvidenceView[]>([])
const evidenceLoading = ref(false)
const evidenceError = ref<ApiError | null>(null)
const previewItem = ref<TestEvidenceView | null>(null)
const uploadRunId = ref('')
const uploadType = ref('SCREENSHOT')
const uploading = ref(false)

async function loadEvidence(): Promise<void> {
  evidenceLoading.value = true
  evidenceError.value = null
  try {
    const res = await listTestEvidence({
      runId: evidenceRunFilter.value.trim() || undefined,
      buildId: evidenceBuildFilter.value.trim() || undefined,
    })
    evidences.value = Array.isArray(res) ? res : []
  } catch (caught) {
    evidenceError.value = normalizeError(caught)
    reportError(evidenceError.value)
  } finally {
    evidenceLoading.value = false
  }
}

async function handleEvidenceUpload(event: Event): Promise<void> {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  const runId = uploadRunId.value.trim() || target.value
  if (!runId) {
    pushToast(t('请先填写关联的 runId 再上传证据'), 'error')
    return
  }
  uploading.value = true
  try {
    await uploadTestEvidence(runId, uploadType.value, file)
    pushToast(t('测试证据已归档'), 'success')
    await loadEvidence()
  } catch (caught) {
    reportError(normalizeError(caught))
  } finally {
    uploading.value = false
    ;(event.target as HTMLInputElement).value = ''
  }
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`
}

function clearSecondaryTabCaches(): void {
  webhooks.value = []
  webhooksError.value = null
  expandedDeliveryId.value = ''
  replayTarget.value = null
  evidences.value = []
  evidenceError.value = null
  previewItem.value = null
}

watch(
  target,
  (value) => {
    input.value = value
    if (value) {
      webhookRunFilter.value = value
      evidenceRunFilter.value = value
      uploadRunId.value = value
    }
    clearSecondaryTabCaches()
    refreshRunPanels()
    if (activeTab.value === 'webhooks') void loadWebhooks()
    if (activeTab.value === 'evidence') void loadEvidence()
  },
  { immediate: true },
)

watch(activeTab, (tab) => {
  if (tab === 'webhooks' && webhooks.value.length === 0) void loadWebhooks()
  if (tab === 'evidence' && evidences.value.length === 0) void loadEvidence()
})

watch(refreshTick, () => {
  clearSecondaryTabCaches()
  refreshRunPanels()
  if (activeTab.value === 'webhooks') void loadWebhooks()
  if (activeTab.value === 'evidence') void loadEvidence()
})
</script>

<template>
  <div class="page-shell page-stack">
    <PageHeader
      eyebrow="Operations · Webhooks · Evidence"
      :title="t('运行与证据')"
      :description="t('核对单次运行恢复条件与费用、排查并重放 Webhook 终态回调，以及预览归档的测试证据。')"
    >
      <template #actions>
        <UiSegmented
          v-model="activeTab"
          :options="[
            { value: 'run', label: t('运行详情') },
            { value: 'webhooks', label: t('Webhook 投递'), badge: webhooks.length || undefined },
            { value: 'evidence', label: t('测试证据归档'), badge: evidences.length || undefined },
          ]"
        />
      </template>
    </PageHeader>

    <template v-if="activeTab === 'run'">
      <form class="query-bar" @submit.prevent="submitRunQuery">
        <label for="run-query" class="form-label">runId</label>
        <input
          id="run-query"
          v-model="input"
          class="input mono query-bar__input"
          autocomplete="off"
          required
          :placeholder="t('粘贴运行 ID')"
        />
        <UiButton type="submit" variant="primary" :disabled="!input.trim()">{{ t('查询') }}</UiButton>
      </form>

      <section v-if="!target" class="panel panel__body">
        {{ t('也可以从审计查询或工作流节点中点击 runId 直接下钻。') }}
        <RouterLink to="/audit">{{ t('审计查询') }} →</RouterLink>
      </section>

      <template v-else>
        <div class="chip mono">{{ target }}</div>
        <div class="panels">
          <section v-for="key in sections" :key="key" class="panel">
            <div class="panel__head">
              <h2 class="panel__title">{{ t(titles[key]) }}</h2>
              <RouterLink v-if="key === 'hooks'" to="/hooks">{{ t('Hook 规则') }} →</RouterLink>
            </div>
            <div class="panel__body page-stack" aria-live="polite">
              <template v-if="failures[key]">
                <div class="inline-alert inline-alert--danger" role="alert">
                  <span>{{ failures[key] }}</span>
                </div>
                <UiButton variant="secondary" size="sm" @click="loadPanel(key, revision)">
                  {{ t('重试') }}
                </UiButton>
              </template>
              <template v-else-if="key === 'resume-verification' && verification">
                <div class="button-row">
                  <StatusChip
                    :tone="verification.passed ? 'success' : 'warning'"
                    :label="verification.passed ? t('校验通过') : t('未通过校验')"
                  />
                  <span class="chip mono">{{ verification.resumable }} · {{ verification.reasonCode }}</span>
                </div>
                <p>{{ verification.explanation }}</p>
                <p v-if="verification.impactScope" class="field-help">{{ verification.impactScope }}</p>
                <p v-if="verification.remediation" class="field-help">{{ verification.remediation }}</p>
                <div v-for="check in verification.checks" :key="check.name" class="line">
                  <strong>{{ check.name }} · {{ check.status }}</strong>
                  <p class="panel__meta">{{ check.detail }}</p>
                </div>
              </template>
              <template v-else-if="key === 'cost' && cost">
                <div class="button-row">
                  <StatusChip
                    :label="cost.complete ? t('计价完整') : t('计价不完整')"
                    :tone="cost.complete ? 'success' : 'warning'"
                  />
                  <span class="panel__meta">{{ cost.scope }} · {{ t('失败调用') }} {{ cost.failedCallCount }}</span>
                </div>
                <strong v-for="total in cost.totals" :key="total.currency" class="price mono tabular">
                  {{ total.amount }} {{ total.currency }}
                </strong>
                <p v-if="!cost.totals.length" class="panel__meta">{{ t('暂无可计价记录') }}</p>
                <p v-for="(line, i) in cost.lines" :key="i" class="line mono tabular">
                  {{ line.provider }} / {{ line.model }} × {{ line.callCount }} ·
                  <strong>{{ line.amount }} {{ line.currency }}</strong>
                </p>
              </template>
              <template v-else-if="key === 'work-orders' && data['work-orders']">
                <p v-if="!data['work-orders'].items.length" class="panel__meta">
                  {{ t('本次运行没有委派工单。') }}
                </p>
                <div v-for="item in data['work-orders'].items" :key="item.workOrderId" class="line">
                  <div class="button-row">
                    <span class="mono">{{ item.workOrderId }}</span>
                    <StatusChip :label="item.status" tone="info" />
                  </div>
                  <p class="panel__meta">{{ item.targetProfileName }} · {{ item.resultSummary || '—' }}</p>
                </div>
              </template>
              <template v-else-if="key === 'hooks' && data.hooks">
                <p v-if="!data.hooks.length" class="panel__meta">
                  {{ t('本次运行没有 Hook 执行记录。') }}
                </p>
                <div v-for="item in data.hooks" :key="item.id" class="line">
                  <span class="mono">{{ item.hookPoint }} · {{ item.decision || item.status }}</span>
                  <span class="panel__meta">{{ item.hookName }}</span>
                </div>
              </template>
              <p v-else class="panel__meta">{{ t('加载中…') }}</p>
            </div>
          </section>
        </div>
      </template>
    </template>

    <section v-else-if="activeTab === 'webhooks'" class="panel">
      <header class="panel__head query-head">
        <div class="panel__title-group">
          <h2 class="panel__title">{{ t('Webhook 终态投递记录') }}</h2>
          <span class="panel__meta">{{ t('查看固化签名载荷（含真实 Token 聚合与证据摘要）并支持失败重放。') }}</span>
        </div>
        <div class="button-row">
          <input
            v-model="webhookRunFilter"
            class="input mono filter-sm"
            type="text"
            :placeholder="t('按 runId 筛选')"
            @change="loadWebhooks"
          />
          <select v-model="webhookStatusFilter" class="select filter-sm" @change="loadWebhooks">
            <option value="">{{ t('全部状态') }}</option>
            <option v-for="st in WEBHOOK_DELIVERY_STATUSES" :key="st" :value="st">{{ st }}</option>
          </select>
          <UiButton variant="secondary" size="sm" :loading="webhooksLoading" @click="loadWebhooks">
            {{ t('查询') }}
          </UiButton>
        </div>
      </header>

      <ErrorState v-if="webhooksError" :title="t('投递记录加载失败')" :error="webhooksError" @retry="loadWebhooks" />
      <div v-else-if="webhooks.length === 0" class="panel__body">
        <EmptyState
          icon="bell"
          :title="t('暂无 Webhook 投递记录')"
          :description="t('发起带 callbackUrl 的异步运行或工作流后，终态回调投递会落库显示在此。')"
        />
      </div>
      <div v-else class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>deliveryId</th>
              <th>runId</th>
              <th>{{ t('状态') }}</th>
              <th class="num">HTTP</th>
              <th class="num">{{ t('尝试次数') }}</th>
              <th>{{ t('下次重试 / 更新') }}</th>
              <th class="num">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="item in webhooks" :key="item.deliveryId">
              <tr>
                <td class="mono">{{ item.deliveryId }}</td>
                <td class="mono">{{ item.runId }}</td>
                <td><StatusChip :label="item.status" :tone="deliveryTone(item.status)" /></td>
                <td class="num mono tabular">{{ item.lastHttpStatus ?? '—' }}</td>
                <td class="num mono tabular">{{ item.attemptCount }} / {{ item.maxAttempts }}</td>
                <td class="mono">{{ formatDateTime(item.nextRetryAt || item.updatedAt || item.createdAt) }}</td>
                <td class="num">
                  <div class="button-row button-row--end">
                    <UiButton
                      variant="ghost"
                      size="sm"
                      @click="
                        expandedDeliveryId =
                          expandedDeliveryId === item.deliveryId ? '' : item.deliveryId
                      "
                    >
                      {{ t('详情') }}
                    </UiButton>
                    <UiButton
                      variant="secondary"
                      size="sm"
                      :disabled="!canReplayWebhookStatus(item.status)"
                      :title="
                        canReplayWebhookStatus(item.status)
                          ? t('重新触发死信/沙箱拦截投递')
                          : t('仅 DEAD_LETTER 或 FAILED_SANDBOX 状态支持重放')
                      "
                      @click="replayTarget = item"
                    >
                      {{ t('重放') }}
                    </UiButton>
                  </div>
                </td>
              </tr>
              <tr v-if="expandedDeliveryId === item.deliveryId">
                <td colspan="7" class="expand-cell">
                  <div v-if="item.lastError" class="inline-alert inline-alert--danger">
                    <span>{{ item.lastError }}</span>
                  </div>
                  <div class="panel__meta mono">
                    {{ t('作用域') }}: {{ item.projectId }}/{{ item.env }} ·
                    {{ t('受理时间') }}: {{ formatDateTime(item.createdAt) }} ·
                    {{ t('回调头名（脱敏）') }}:
                    {{ item.headerNames.length > 0 ? item.headerNames.join(', ') : '—' }}
                  </div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </section>

    <section v-else class="panel">
      <header class="panel__head query-head">
        <div class="panel__title-group">
          <h2 class="panel__title">{{ t('测试证据归档') }}</h2>
          <span class="panel__meta">{{ t('支持按 runId 筛选截图、日志与报告证据，带 SHA-256 校验与安全预览。') }}</span>
        </div>
        <div class="button-row">
          <input
            v-model="evidenceRunFilter"
            class="input mono filter-sm"
            type="text"
            :placeholder="t('按 runId 筛选')"
            @change="loadEvidence"
          />
          <input
            v-model="evidenceBuildFilter"
            class="input mono filter-sm"
            type="text"
            :placeholder="t('按 buildId 筛选')"
            @change="loadEvidence"
          />
          <UiButton variant="secondary" size="sm" :loading="evidenceLoading" @click="loadEvidence">
            {{ t('查询') }}
          </UiButton>
          <input
            v-model="uploadRunId"
            class="input mono filter-sm"
            type="text"
            :placeholder="t('上传归属 runId')"
          />
          <label class="btn btn--primary btn--sm">
            <AppIcon name="upload" size="13" />
            {{ uploading ? t('上传中...') : t('补充上传') }}
            <input type="file" class="sr-only" :disabled="uploading" @change="handleEvidenceUpload" />
          </label>
        </div>
      </header>

      <ErrorState v-if="evidenceError" :title="t('证据列表加载失败')" :error="evidenceError" @retry="loadEvidence" />
      <div v-else-if="evidences.length === 0" class="panel__body">
        <EmptyState
          icon="archive"
          :title="t('暂无归档测试证据')"
          :description="t('可填写 runId 后点击右上角「补充上传」，或在自动化运行中自动归档截图与报告。')"
        />
      </div>
      <div v-else class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>{{ t('类型') }}</th>
              <th>evidenceId / MIME</th>
              <th>runId / buildId</th>
              <th class="num">{{ t('大小') }}</th>
              <th>SHA-256</th>
              <th>{{ t('时间') }}</th>
              <th class="num">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="ev in evidences" :key="ev.evidenceId">
              <td><StatusChip :label="ev.evidenceType" tone="info" /></td>
              <td class="mono">
                <div>{{ ev.evidenceId }}</div>
                <div class="panel__meta">{{ ev.mimeType }}</div>
              </td>
              <td class="mono">
                <div>{{ ev.runId || '—' }}</div>
                <div v-if="ev.buildId || ev.caseId" class="panel__meta">
                  {{ [ev.buildId, ev.caseId].filter(Boolean).join(' · ') }}
                </div>
              </td>
              <td class="num mono tabular">{{ formatBytes(ev.sizeBytes) }}</td>
              <td>
                <div class="button-row">
                  <span class="mono truncate sha-cell">{{ ev.sha256 }}</span>
                  <CopyButton :value="ev.sha256" :label="t('复制')" />
                </div>
              </td>
              <td class="mono">{{ formatDateTime(ev.createdAt) }}</td>
              <td class="num">
                <UiButton variant="secondary" size="sm" @click="previewItem = ev">
                  <AppIcon name="eye" size="13" />
                  {{ t('预览 / 下载') }}
                </UiButton>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <EvidencePreviewModal :evidence="previewItem" @close="previewItem = null" />

    <ConfirmDialog
      :open="replayTarget !== null"
      :title="t('确认重放该 Webhook 投递？')"
      :description="
        replayTarget
          ? t('将重新投递记录 {id}（runId: {runId}）。', {
              id: replayTarget.deliveryId,
              runId: replayTarget.runId,
            })
          : ''
      "
      :confirm-label="t('确认重放')"
      :pending="replaying"
      @cancel="replayTarget = null"
      @confirm="confirmReplay"
    />
  </div>
</template>

<style scoped>
.query-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.query-bar__input {
  max-width: 380px;
}

.query-head {
  flex-wrap: wrap;
}

.filter-sm {
  width: 165px;
  height: 30px;
  font-size: var(--fs-12);
}

.panels {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
  gap: var(--space-4);
}

.line {
  padding-top: var(--space-2);
  border-top: 1px solid var(--qos-border-subtle);
}

.price {
  font-size: var(--fs-20);
}

.table-wrap {
  overflow-x: auto;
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
  padding: 10px var(--space-4);
  border-bottom: 1px solid var(--qos-border-default);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  font-weight: 500;
  text-align: left;
  white-space: nowrap;
}

.data-table td {
  padding: 10px var(--space-4);
  border-bottom: 1px solid var(--qos-border-subtle);
}

.data-table .num {
  text-align: right;
}

.url-cell {
  max-width: 240px;
}

.sha-cell {
  max-width: 110px;
  font-size: var(--fs-12);
  color: var(--qos-text-muted);
}

.button-row--end {
  justify-content: flex-end;
}

.expand-cell {
  padding: var(--space-4);
  background: var(--qos-surface-2);
}
</style>
