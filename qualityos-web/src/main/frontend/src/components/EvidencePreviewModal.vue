<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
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
const isImage = ref(false)
const isText = ref(false)

function revokeUrl(): void {
  if (objectUrl.value) {
    URL.revokeObjectURL(objectUrl.value)
    objectUrl.value = ''
  }
}

watch(
  () => props.evidence,
  async (item) => {
    revokeUrl()
    textContent.value = ''
    errorText.value = ''
    isImage.value = false
    isText.value = false
    if (!item) return

    loading.value = true
    try {
      const { blob, contentType } = await fetchEvidenceContent(item.evidenceId)
      objectUrl.value = URL.createObjectURL(blob)
      if (contentType.startsWith('image/')) {
        isImage.value = true
      } else if (
        contentType.startsWith('text/') ||
        contentType.includes('json') ||
        contentType.includes('xml') ||
        contentType.includes('yaml')
      ) {
        isText.value = true
        textContent.value = await blob.text()
      }
    } catch (caught) {
      errorText.value = normalizeError(caught).message
    } finally {
      loading.value = false
    }
  },
)

onBeforeUnmount(() => {
  revokeUrl()
})
</script>

<template>
  <UiModal
    :open="evidence !== null"
    max-width="860px"
    :title="evidence ? evidence.filename : t('证据预览')"
    :subtitle="evidence ? `${evidence.evidenceType} · ${evidence.contentType}` : ''"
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
        <img :src="objectUrl" :alt="evidence.filename" class="image-stage__img" />
      </div>
      <UiCodeBlock
        v-else-if="isText"
        :code="textContent"
        :label="evidence.filename"
        :format-json="evidence.contentType.includes('json')"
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
        :download="evidence.filename"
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
