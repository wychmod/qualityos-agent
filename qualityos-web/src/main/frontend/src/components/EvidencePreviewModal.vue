<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import CopyButton from './CopyButton.vue'
import UiButton from './UiButton.vue'
import UiCodeBlock from './UiCodeBlock.vue'
import UiModal from './UiModal.vue'
import { fetchEvidenceContent, type TestEvidenceView } from '../api/evidence'
import { normalizeError } from '../api/client'
import { t } from '../i18n'

const props = defineProps<{
  evidence: TestEvidenceView | null
}>()

const emit = defineEmits<{
  close: []
}>()

const loading = ref(false)
const errorText = ref('')
const objectUrl = ref('')
const textContent = ref('')
const resolvedContentType = ref('')
const isImage = ref(false)
const isText = ref(false)
let loadSeq = 0

function inferExtension(mime: string): string {
  const lower = mime.toLowerCase()
  if (lower.includes('png')) return '.png'
  if (lower.includes('jpeg') || lower.includes('jpg')) return '.jpg'
  if (lower.includes('webp')) return '.webp'
  if (lower.includes('json')) return '.json'
  if (lower.includes('xml')) return '.xml'
  if (lower.includes('yaml') || lower.includes('yml')) return '.yaml'
  if (lower.includes('html')) return '.html'
  if (lower.startsWith('text/')) return '.txt'
  if (lower.includes('zip')) return '.zip'
  return ''
}

const effectiveMime = computed(() =>
  (props.evidence?.mimeType || resolvedContentType.value || 'application/octet-stream').trim(),
)

const displayTitle = computed(() => {
  if (!props.evidence) return t('证据预览')
  return props.evidence.caseId
    ? `${props.evidence.caseId} · ${props.evidence.evidenceId}`
    : props.evidence.evidenceId
})

const downloadFilename = computed(() => {
  if (!props.evidence) return 'evidence'
  return `${props.evidence.evidenceId}${inferExtension(effectiveMime.value)}`
})

const isJsonText = computed(() => effectiveMime.value.toLowerCase().includes('json'))

function revokeUrl(): void {
  if (objectUrl.value) {
    URL.revokeObjectURL(objectUrl.value)
    objectUrl.value = ''
  }
}

watch(
  () => props.evidence,
  async (item) => {
    const seq = ++loadSeq
    revokeUrl()
    textContent.value = ''
    resolvedContentType.value = ''
    errorText.value = ''
    isImage.value = false
    isText.value = false
    if (!item) {
      loading.value = false
      return
    }

    loading.value = true
    try {
      const { blob, contentType } = await fetchEvidenceContent(item.evidenceId)
      if (seq !== loadSeq || props.evidence?.evidenceId !== item.evidenceId) {
        return
      }
      const mime = (contentType || item.mimeType || '').toLowerCase()
      resolvedContentType.value = mime
      const nextUrl = URL.createObjectURL(blob)
      if (seq !== loadSeq || props.evidence?.evidenceId !== item.evidenceId) {
        URL.revokeObjectURL(nextUrl)
        return
      }
      objectUrl.value = nextUrl
      if (mime.startsWith('image/')) {
        isImage.value = true
      } else if (
        mime.startsWith('text/') ||
        mime.includes('json') ||
        mime.includes('xml') ||
        mime.includes('yaml')
      ) {
        const text = await blob.text()
        if (seq !== loadSeq || props.evidence?.evidenceId !== item.evidenceId) {
          return
        }
        isText.value = true
        textContent.value = text
      }
    } catch (caught) {
      if (seq === loadSeq) {
        errorText.value = normalizeError(caught).message
      }
    } finally {
      if (seq === loadSeq) {
        loading.value = false
      }
    }
  },
)

onBeforeUnmount(() => {
  loadSeq += 1
  revokeUrl()
})
</script>

<template>
  <UiModal
    :open="evidence !== null"
    max-width="860px"
    :title="displayTitle"
    :subtitle="evidence ? `${evidence.evidenceType} · ${effectiveMime}` : ''"
    @close="emit('close')"
  >
    <div v-if="evidence" class="page-stack">
      <div class="meta-bar mono">
        <span>SHA-256: {{ evidence.sha256 }}</span>
        <CopyButton :value="evidence.sha256" :label="t('复制摘要')" />
      </div>

      <div v-if="loading" class="inline-alert">
        <span>{{ t('正在安全加载证据内容...') }}</span>
      </div>
      <div v-else-if="errorText" class="inline-alert inline-alert--danger" role="alert">
        <span>{{ errorText }}</span>
      </div>
      <div v-else-if="isImage && objectUrl" class="image-stage">
        <img :src="objectUrl" :alt="displayTitle" class="image-stage__img" />
      </div>
      <UiCodeBlock
        v-else-if="isText"
        :code="textContent"
        :label="downloadFilename"
        :format-json="isJsonText"
        max-height="460px"
      />
      <div v-else class="inline-alert">
        <span>{{ t('当前文件类型不支持内嵌预览，请点击下方按钮下载查看。') }}</span>
      </div>
    </div>

    <template #footer>
      <UiButton variant="secondary" @click="emit('close')">{{ t('关闭') }}</UiButton>
      <a
        v-if="evidence && objectUrl"
        :href="objectUrl"
        :download="downloadFilename"
        class="btn btn--primary"
      >
        {{ t('下载原文件') }}
      </a>
    </template>
  </UiModal>
</template>

<style scoped>
.meta-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.image-stage {
  display: flex;
  justify-content: center;
  padding: var(--space-3);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.image-stage__img {
  max-width: 100%;
  max-height: 62vh;
  border-radius: var(--qos-radius-sm);
  object-fit: contain;
}
</style>
