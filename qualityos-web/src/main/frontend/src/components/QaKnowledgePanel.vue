<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import AppIcon from './AppIcon.vue'
import ConfirmDialog from './ConfirmDialog.vue'
import EmptyState from './EmptyState.vue'
import ErrorState from './ErrorState.vue'
import SkeletonBlock from './SkeletonBlock.vue'
import StatusChip from './StatusChip.vue'
import UiButton from './UiButton.vue'
import UiDrawer from './UiDrawer.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  deleteQaDocument,
  ingestQaDocument,
  listQaDocuments,
  searchQaKnowledge,
  type QaKnowledgeDocumentItem,
  type QaKnowledgeHitItem,
} from '../api/qaKnowledge'
import { refreshTick } from '../composables/useRefreshSignal'
import { pushToast, reportError } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'
import {
  QA_DOC_TYPES,
  inferQaDocTypeFromFilename,
  type QaDocTypeValue,
} from '../utils/qaConsole'

const documents = ref<QaKnowledgeDocumentItem[]>([])
const loading = ref(false)
const error = ref<ApiError | null>(null)

const docTypeFilter = ref('')
const versionFilter = ref('')
const sourceKeyFilter = ref('')

const ingestOpen = ref(false)
const ingestSourceKey = ref('')
const ingestDocType = ref<QaDocTypeValue>('PRD_MARKDOWN')
const ingestVersion = ref('1.0')
const ingestTags = ref('')
const ingestContent = ref('')
const ingestSubmitting = ref(false)
const ingestError = ref('')

const deleteTarget = ref<QaKnowledgeDocumentItem | null>(null)
const deleting = ref(false)

const searchQuery = ref('')
const searchDocType = ref('')
const searchTag = ref('')
const searchTopK = ref(5)
const searching = ref(false)
const searchHits = ref<QaKnowledgeHitItem[]>([])
const searchDegraded = ref(false)
const searchDegradeReason = ref('')
const hasSearched = ref(false)

async function loadDocuments(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const res = await listQaDocuments({
      docType: docTypeFilter.value || undefined,
      version: versionFilter.value.trim() || undefined,
      sourceKey: sourceKeyFilter.value.trim() || undefined,
    })
    documents.value = Array.isArray(res) ? res : []
  } catch (caught) {
    error.value = normalizeError(caught)
    reportError(error.value)
  } finally {
    loading.value = false
  }
}

async function handleDropOrFile(file: File): Promise<void> {
  ingestSourceKey.value = ingestSourceKey.value.trim() || file.name
  ingestDocType.value = inferQaDocTypeFromFilename(file.name)
  ingestContent.value = await file.text()
  ingestError.value = ''
}

function onFileSelect(event: Event): void {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (file) void handleDropOrFile(file)
}

function onDropFile(event: DragEvent): void {
  event.preventDefault()
  const file = event.dataTransfer?.files?.[0]
  if (file) void handleDropOrFile(file)
}

async function submitIngest(): Promise<void> {
  if (!ingestSourceKey.value.trim() || !ingestContent.value.trim()) {
    ingestError.value = t('来源键 (sourceKey) 与文档正文不能为空')
    return
  }
  ingestError.value = ''
  ingestSubmitting.value = true
  try {
    const tags = ingestTags.value
      .split(',')
      .map((s) => s.trim())
      .filter((s) => s.length > 0)
    await ingestQaDocument({
      sourceKey: ingestSourceKey.value.trim(),
      docType: ingestDocType.value,
      version: ingestVersion.value.trim() || '1.0',
      tags,
      content: ingestContent.value,
    })
    pushToast(t('测开文档已入库并建索引'), 'success')
    ingestOpen.value = false
    ingestSourceKey.value = ''
    ingestContent.value = ''
    ingestTags.value = ''
    await loadDocuments()
  } catch (caught) {
    ingestError.value = normalizeError(caught).message
  } finally {
    ingestSubmitting.value = false
  }
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value) return
  deleting.value = true
  try {
    await deleteQaDocument(deleteTarget.value.docId)
    pushToast(t('文档已删除'), 'success')
    deleteTarget.value = null
    await loadDocuments()
  } catch (caught) {
    reportError(normalizeError(caught))
  } finally {
    deleting.value = false
  }
}

async function runSearch(): Promise<void> {
  if (!searchQuery.value.trim()) return
  searching.value = true
  hasSearched.value = true
  try {
    const res = await searchQaKnowledge({
      query: searchQuery.value.trim(),
      docType: searchDocType.value || undefined,
      tag: searchTag.value.trim() || undefined,
      topK: searchTopK.value,
    })
    searchHits.value = Array.isArray(res?.hits) ? res.hits : []
    searchDegraded.value = Boolean(res?.degraded)
    searchDegradeReason.value = res?.degradeReason ?? ''
  } catch (caught) {
    reportError(normalizeError(caught))
  } finally {
    searching.value = false
  }
}

onMounted(() => {
  void loadDocuments()
})

watch(refreshTick, () => {
  searchHits.value = []
  hasSearched.value = false
  void loadDocuments()
})
</script>

<template>
  <div class="qa-rag page-stack">
    <section class="panel">
      <header class="panel__head qa-rag__head">
        <div class="panel__title-group">
          <h2 class="panel__title">{{ t('测开领域文档库') }}</h2>
          <span class="panel__meta">
            {{ t('按项目/环境严格隔离；支持 PRD、OpenAPI、SQL DDL、历史缺陷与代码摘要。') }}
          </span>
        </div>
        <div class="button-row">
          <UiButton variant="secondary" size="sm" @click="loadDocuments">
            <AppIcon name="refresh" size="14" />
            {{ t('刷新') }}
          </UiButton>
          <UiButton variant="primary" size="sm" @click="ingestOpen = true">
            <AppIcon name="upload" size="14" />
            {{ t('导入文档') }}
          </UiButton>
        </div>
      </header>

      <div class="qa-rag__filters">
        <select v-model="docTypeFilter" class="select qa-filter-item" @change="loadDocuments">
          <option value="">{{ t('全部文档类型') }}</option>
          <option v-for="dt in QA_DOC_TYPES" :key="dt" :value="dt">{{ dt }}</option>
        </select>
        <input
          v-model="versionFilter"
          class="input qa-filter-item mono"
          type="text"
          :placeholder="t('按版本过滤（如 1.0）')"
          @change="loadDocuments"
        />
        <input
          v-model="sourceKeyFilter"
          class="input qa-filter-item mono"
          type="text"
          :placeholder="t('按 sourceKey 过滤')"
          @change="loadDocuments"
        />
      </div>

      <ErrorState
        v-if="error"
        :title="t('测开知识库加载失败')"
        :error="error"
        :retry-label="t('重试')"
        @retry="loadDocuments"
      />
      <div v-else-if="loading" class="panel__body page-stack">
        <SkeletonBlock height="40px" />
        <SkeletonBlock height="40px" />
      </div>
      <div v-else-if="documents.length === 0" class="panel__body">
        <EmptyState
          icon="archive"
          :title="t('当前项目尚无测开领域文档')"
          :description="t('点击右上角「导入文档」拖入 PRD Markdown、OpenAPI YAML 或 SQL DDL。')"
        />
      </div>
      <div v-else class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>{{ t('类型') }}</th>
              <th>sourceKey</th>
              <th>{{ t('版本') }}</th>
              <th>{{ t('标签') }}</th>
              <th>{{ t('更新时间') }}</th>
              <th class="num">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="doc in documents" :key="doc.docId">
              <td><StatusChip :label="doc.docType" tone="accent" /></td>
              <td class="mono">{{ doc.sourceKey }}</td>
              <td class="mono">{{ doc.version || '—' }}</td>
              <td>
                <div class="button-row">
                  <span v-for="tag in doc.tags || []" :key="tag" class="chip">{{ tag }}</span>
                </div>
              </td>
              <td class="mono">{{ formatDateTime(doc.updatedAt || doc.createdAt) }}</td>
              <td class="num">
                <UiButton variant="danger" size="sm" @click="deleteTarget = doc">
                  {{ t('删除') }}
                </UiButton>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section class="panel">
      <header class="panel__head">
        <div class="panel__title-group">
          <h2 class="panel__title">{{ t('混合检索在线调试台') }}</h2>
          <span class="panel__meta">{{ t('BM25 精准关键词 + 向量语义双路召回融合排序') }}</span>
        </div>
      </header>
      <div class="panel__body page-stack">
        <form class="search-form" @submit.prevent="runSearch">
          <input
            v-model="searchQuery"
            class="input search-form__query"
            type="text"
            :placeholder="t('输入业务规则或精确错误码，如 ERR_AUTH_4012...')"
          />
          <select v-model="searchDocType" class="select search-form__opt">
            <option value="">{{ t('全类型') }}</option>
            <option v-for="dt in QA_DOC_TYPES" :key="dt" :value="dt">{{ dt }}</option>
          </select>
          <input
            v-model="searchTag"
            class="input search-form__opt"
            type="text"
            :placeholder="t('标签（可选）')"
          />
          <UiButton type="submit" variant="primary" :loading="searching">
            <AppIcon name="search" size="14" />
            {{ t('检索') }}
          </UiButton>
        </form>

        <div v-if="searchDegraded" class="inline-alert inline-alert--warning">
          <span>
            {{ t('当前未配置外部向量模型，已自动降级为本地 BM25 词法检索') }}
            <template v-if="searchDegradeReason">（{{ searchDegradeReason }}）</template>
          </span>
        </div>

        <div v-if="hasSearched && !searching && searchHits.length === 0" class="inline-alert">
          <span>{{ t('未命中匹配片段，请尝试调整关键词或放宽过滤条件。') }}</span>
        </div>

        <div v-else-if="searchHits.length > 0" class="hit-list">
          <article v-for="(hit, idx) in searchHits" :key="hit.chunkId || idx" class="hit-card">
            <div class="hit-card__head">
              <div class="button-row">
                <StatusChip v-if="hit.docType" :label="hit.docType" tone="info" />
                <strong class="mono">{{ hit.sourceKey }}</strong>
                <span v-if="hit.version" class="chip">v{{ hit.version }}</span>
              </div>
              <span class="mono tabular hit-card__score">
                {{ t('相关度') }} {{ Number(hit.score || 0).toFixed(3) }}
              </span>
            </div>
            <div class="score-bar">
              <div
                class="score-bar__fill"
                :style="{ width: `${Math.min(100, Math.max(8, Number(hit.score || 0) * 100))}%` }"
              />
            </div>
            <pre class="hit-card__content mono">{{ hit.content || hit.snippet }}</pre>
          </article>
        </div>
      </div>
    </section>

    <UiDrawer
      :open="ingestOpen"
      width="620px"
      :title="t('导入测开领域文档')"
      :subtitle="t('支持直接拖拽 .md / .yaml / .sql / .json 文件自动识别文档类型。')"
      @close="ingestOpen = false"
    >
      <form id="qa-ingest-form" class="page-stack" @submit.prevent="submitIngest">
        <div v-if="ingestError" class="inline-alert inline-alert--danger" role="alert">
          <span>{{ ingestError }}</span>
        </div>

        <div class="drop-zone" @dragover.prevent @drop="onDropFile">
          <span>{{ t('拖拽文件到此处，或') }}</span>
          <label class="btn btn--secondary btn--sm">
            {{ t('浏览本地文件') }}
            <input type="file" accept=".md,.markdown,.yaml,.yml,.json,.sql,.txt" class="sr-only" @change="onFileSelect" />
          </label>
        </div>

        <div class="two-col">
          <label class="form-field">
            <span class="form-label">sourceKey</span>
            <input v-model="ingestSourceKey" class="input mono" type="text" placeholder="prd/login-rules.md" />
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('文档类型 (docType)') }}</span>
            <select v-model="ingestDocType" class="select">
              <option v-for="dt in QA_DOC_TYPES" :key="dt" :value="dt">{{ dt }}</option>
            </select>
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('版本') }}</span>
            <input v-model="ingestVersion" class="input mono" type="text" placeholder="1.0" />
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('标签（逗号分隔）') }}</span>
            <input v-model="ingestTags" class="input" type="text" placeholder="auth, login" />
          </label>
        </div>

        <label class="form-field">
          <span class="form-label">{{ t('文档正文') }}</span>
          <textarea v-model="ingestContent" class="textarea mono" rows="12" />
        </label>
      </form>
      <template #footer>
        <UiButton variant="secondary" @click="ingestOpen = false">{{ t('取消') }}</UiButton>
        <UiButton type="submit" form="qa-ingest-form" variant="primary" :loading="ingestSubmitting">
          {{ t('导入并索引') }}
        </UiButton>
      </template>
    </UiDrawer>

    <ConfirmDialog
      :open="deleteTarget !== null"
      :title="t('确认删除该测开文档？')"
      :description="deleteTarget ? t('删除 {key} 后，其切片索引将一并移除。', { key: deleteTarget.sourceKey }) : ''"
      :confirm-label="t('确认删除')"
      danger
      :pending="deleting"
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    />
  </div>
</template>

<style scoped>
.qa-rag__head {
  flex-wrap: wrap;
}

.qa-rag__filters {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-5);
  border-bottom: 1px solid var(--qos-border-subtle);
  background: var(--qos-surface-2);
}

.qa-filter-item {
  width: 200px;
  height: 32px;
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

.search-form {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.search-form__query {
  flex: 1 1 260px;
}

.search-form__opt {
  width: 160px;
}

.hit-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.hit-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.hit-card__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.hit-card__score {
  color: var(--qos-brand);
  font-size: var(--fs-12);
  font-weight: 600;
}

.score-bar {
  height: 5px;
  overflow: hidden;
  border-radius: var(--qos-radius-pill);
  background: var(--qos-border-default);
}

.score-bar__fill {
  height: 100%;
  border-radius: var(--qos-radius-pill);
  background: var(--qos-brand);
}

.hit-card__content {
  margin: 0;
  overflow: auto;
  max-height: 200px;
  padding: var(--space-3);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-1);
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  white-space: pre-wrap;
}

.drop-zone {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: var(--space-3);
  padding: var(--space-5);
  border: 1px dashed var(--qos-border-strong);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  font-size: var(--fs-13);
}

.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

@media (max-width: 639px) {
  .two-col {
    grid-template-columns: 1fr;
  }
}
</style>
