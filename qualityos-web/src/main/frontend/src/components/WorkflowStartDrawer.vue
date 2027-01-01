<script setup lang="ts">
import { ref, watch } from 'vue'
import UiButton from './UiButton.vue'
import UiDrawer from './UiDrawer.vue'
import { startWorkflow, type WorkflowRunDetailView } from '../api/workflows'
import { normalizeError } from '../api/client'
import { presetVarsForWorkflow, validateJsonObjectText } from '../utils/qaConsole'
import { pushToast } from '../composables/useUiFeedback'
import { t } from '../i18n'

const props = defineProps<{
  open: boolean
  workflowName: string
}>()

const emit = defineEmits<{
  close: []
  started: [detail: WorkflowRunDetailView]
}>()

const varsText = ref('{}')
const asyncMode = ref(true)
const showAdvanced = ref(false)
const maxTotalTokens = ref('')
const maxTimeoutSeconds = ref('')
const callbackUrl = ref('')
const submitting = ref(false)
const errorText = ref('')

watch(
  () => [props.open, props.workflowName] as const,
  ([isOpen, name]) => {
    if (isOpen) {
      varsText.value = presetVarsForWorkflow(name)
      asyncMode.value = true
      showAdvanced.value = false
      maxTotalTokens.value = ''
      maxTimeoutSeconds.value = ''
      callbackUrl.value = ''
      errorText.value = ''
    }
  },
)

async function handleSubmit(): Promise<void> {
  const check = validateJsonObjectText(varsText.value)
  if (!check.ok) {
    errorText.value = check.error
    return
  }
  errorText.value = ''
  submitting.value = true
  try {
    const tokens = maxTotalTokens.value.trim() ? Number(maxTotalTokens.value.trim()) : null
    const timeout = maxTimeoutSeconds.value.trim() ? Number(maxTimeoutSeconds.value.trim()) : null
    const detail = await startWorkflow(props.workflowName, {
      vars: varsText.value.trim() || '{}',
      async: asyncMode.value,
      maxTotalTokens: tokens && Number.isFinite(tokens) && tokens > 0 ? tokens : null,
      maxTimeoutSeconds: timeout && Number.isFinite(timeout) && timeout > 0 ? timeout : null,
      callbackUrl: callbackUrl.value.trim() || null,
    })
    pushToast(t('工作流 {name} 已启动', { name: props.workflowName }), 'success')
    emit('started', detail)
  } catch (caught) {
    errorText.value = normalizeError(caught).message
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <UiDrawer
    :open="open"
    :title="t('启动工作流：{name}', { name: workflowName })"
    :subtitle="t('填写启动变量（JSON 对象）与可选预算覆写，提交后自动追踪节点进度。')"
    @close="emit('close')"
  >
    <form id="start-workflow-form" class="drawer-form" @submit.prevent="handleSubmit">
      <div v-if="errorText" class="inline-alert inline-alert--danger" role="alert">
        <span>{{ errorText }}</span>
      </div>

      <label class="form-field">
        <span class="form-label">
          <span>{{ t('启动变量 (vars JSON)') }}</span>
          <button
            type="button"
            class="btn btn--ghost btn--sm"
            @click="varsText = presetVarsForWorkflow(workflowName)"
          >
            {{ t('填充预设变量') }}
          </button>
        </span>
        <textarea v-model="varsText" class="textarea mono" rows="6" spellcheck="false" />
        <span class="field-help">{{ t('节点模板通过 vars.xxx 占位符读取此处字段。') }}</span>
      </label>

      <label class="opt-in">
        <input v-model="asyncMode" type="checkbox" />
        <span>{{ t('异步执行（推荐：立即返回 runId 并自动轮询节点进度，避免长任务超时）') }}</span>
      </label>

      <div class="advanced-section">
        <button
          type="button"
          class="btn btn--ghost btn--sm"
          @click="showAdvanced = !showAdvanced"
        >
          {{ showAdvanced ? t('收起高级预算配置') : t('展开高级预算与回调配置') }}
        </button>

        <div v-if="showAdvanced" class="advanced-grid">
          <label class="form-field">
            <span class="form-label">{{ t('最大总 Token 预算（可选）') }}</span>
            <input
              v-model="maxTotalTokens"
              class="input mono"
              type="number"
              min="1"
              placeholder="40000"
            />
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('最大超时秒数（可选）') }}</span>
            <input
              v-model="maxTimeoutSeconds"
              class="input mono"
              type="number"
              min="1"
              placeholder="900"
            />
          </label>
          <label class="form-field advanced-grid__full">
            <span class="form-label">{{ t('终态回调 URL（可选，需在沙箱白名单放行）') }}</span>
            <input
              v-model="callbackUrl"
              class="input mono"
              type="url"
              placeholder="https://ci.example.internal/hooks/qualityos"
            />
          </label>
        </div>
      </div>
    </form>

    <template #footer>
      <UiButton variant="secondary" @click="emit('close')">{{ t('取消') }}</UiButton>
      <UiButton type="submit" form="start-workflow-form" variant="primary" :loading="submitting">
        {{ t('确认启动') }}
      </UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.drawer-form {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.advanced-section {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-3);
  padding-top: var(--space-2);
  border-top: 1px solid var(--qos-border-subtle);
}

.advanced-grid {
  display: grid;
  width: 100%;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

.advanced-grid__full {
  grid-column: 1 / -1;
}

@media (max-width: 639px) {
  .advanced-grid {
    grid-template-columns: 1fr;
  }
}
</style>
