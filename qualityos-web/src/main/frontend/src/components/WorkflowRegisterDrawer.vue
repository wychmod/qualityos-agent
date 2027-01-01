<script setup lang="ts">
import { ref, watch } from 'vue'
import UiButton from './UiButton.vue'
import UiDrawer from './UiDrawer.vue'
import { registerWorkflow, type WorkflowDefinitionView } from '../api/workflows'
import { normalizeError } from '../api/client'
import { BUILTIN_WORKFLOW_YAML_TEMPLATES } from '../utils/qaConsole'
import { pushToast } from '../composables/useUiFeedback'
import { t } from '../i18n'

const props = defineProps<{
  open: boolean
}>()

const emit = defineEmits<{
  close: []
  registered: [definition: WorkflowDefinitionView]
}>()

const yamlText = ref(BUILTIN_WORKFLOW_YAML_TEMPLATES['CI-Failure-Triage'] ?? '')
const submitting = ref(false)
const errorText = ref('')

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      errorText.value = ''
    }
  },
)

function applyTemplate(name: string): void {
  const tpl = BUILTIN_WORKFLOW_YAML_TEMPLATES[name]
  if (tpl) {
    yamlText.value = tpl
    errorText.value = ''
  }
}

async function handleSubmit(): Promise<void> {
  if (!yamlText.value.trim()) {
    errorText.value = t('工作流 YAML 定义不能为空')
    return
  }
  errorText.value = ''
  submitting.value = true
  try {
    const def = await registerWorkflow(yamlText.value)
    pushToast(t('工作流 {name} v{version} 已注册', { name: def.name, version: def.version }), 'success')
    emit('registered', def)
  } catch (caught) {
    const normalized = normalizeError(caught)
    errorText.value =
      normalized.httpStatus === 403
        ? t('权限不足（HTTP 403）：注册工作流需要管理员令牌，已保留您当前的 YAML 草稿。')
        : normalized.message
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <UiDrawer
    :open="open"
    width="640px"
    :title="t('注册 / 更新自定义工作流')"
    :subtitle="t('支持复制内置测开流水线起稿；后端会自动执行 DAG 环路与节点合法性校验。')"
    @close="emit('close')"
  >
    <form id="register-workflow-form" class="drawer-form" @submit.prevent="handleSubmit">
      <div v-if="errorText" class="inline-alert inline-alert--danger" role="alert">
        <span>{{ errorText }}</span>
      </div>

      <div class="template-bar">
        <span class="field-help">{{ t('快速套用模板：') }}</span>
        <div class="button-row">
          <button
            v-for="name in Object.keys(BUILTIN_WORKFLOW_YAML_TEMPLATES)"
            :key="name"
            type="button"
            class="btn btn--secondary btn--sm mono"
            @click="applyTemplate(name)"
          >
            {{ name }}
          </button>
        </div>
      </div>

      <label class="form-field">
        <span class="form-label">{{ t('工作流 YAML 文档') }}</span>
        <textarea
          v-model="yamlText"
          class="textarea mono yaml-editor"
          rows="16"
          spellcheck="false"
        />
      </label>
    </form>

    <template #footer>
      <UiButton variant="secondary" @click="emit('close')">{{ t('取消') }}</UiButton>
      <UiButton
        type="submit"
        form="register-workflow-form"
        variant="primary"
        :loading="submitting"
      >
        {{ t('校验并注册') }}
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

.template-bar {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.yaml-editor {
  min-height: 320px;
  font-size: var(--fs-13);
}
</style>
