<script setup lang="ts">
import { ref, watch } from 'vue'
import UiButton from './UiButton.vue'
import UiDrawer from './UiDrawer.vue'
import UiSegmented from './UiSegmented.vue'
import {
  importEvalDataset,
  type EvalDatasetView,
  type EvalTaskType,
  type ImportEvalCasePayload,
  type ImportEvalDatasetPayload,
} from '../api/evals'
import { normalizeError } from '../api/client'
import { QA_SCHEMAS, SAMPLE_EVAL_DATASET_JSON } from '../utils/qaConsole'
import { pushToast } from '../composables/useUiFeedback'
import { t } from '../i18n'

const props = defineProps<{
  open: boolean
}>()

const emit = defineEmits<{
  close: []
  imported: [dataset: EvalDatasetView]
}>()

const mode = ref('json')
const jsonText = ref(SAMPLE_EVAL_DATASET_JSON)

const formName = ref('')
const formVersion = ref('1.0')
const formTaskType = ref<EvalTaskType>('TEST_CASE_GEN')
const formDesc = ref('')
const formCases = ref<
  Array<{
    caseKey: string
    prompt: string
    expectedSchema: string
    requiredTools: string
    forbiddenTools: string
    expectedKeywords: string
    rubricJson: string
  }>
>([])

const submitting = ref(false)
const errorText = ref('')

function emptyCaseRow() {
  return {
    caseKey: `case-${formCases.value.length + 1}`,
    prompt: '',
    expectedSchema: 'qa.test_cases.v1',
    requiredTools: '',
    forbiddenTools: '',
    expectedKeywords: '',
    rubricJson: '{"criteria":[{"name":"coverage","weight":1.0}]}',
  }
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      errorText.value = ''
      if (formCases.value.length === 0) {
        formCases.value.push(emptyCaseRow())
      }
    }
  },
)

function splitCsv(raw: string): string[] {
  return raw
    .split(',')
    .map((s) => s.trim())
    .filter((s) => s.length > 0)
}

async function handleFileUpload(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  jsonText.value = await file.text()
  errorText.value = ''
}

function buildPayload(): ImportEvalDatasetPayload {
  if (mode.value === 'json') {
    const parsed = JSON.parse(jsonText.value) as ImportEvalDatasetPayload
    if (!parsed || typeof parsed !== 'object' || !parsed.name || !parsed.taskType) {
      throw new Error(t('JSON 必须包含 name 与 taskType 字段'))
    }
    return parsed
  }
  if (!formName.value.trim()) {
    throw new Error(t('评测集名称不能为空'))
  }
  const cases: ImportEvalCasePayload[] = formCases.value
    .filter((row) => row.caseKey.trim() && row.prompt.trim())
    .map((row) => ({
      caseKey: row.caseKey.trim(),
      prompt: row.prompt.trim(),
      expectedSchema: row.expectedSchema || null,
      requiredTools: splitCsv(row.requiredTools),
      forbiddenTools: splitCsv(row.forbiddenTools),
      expectedKeywords: splitCsv(row.expectedKeywords),
      rubricJson: row.rubricJson.trim() || null,
    }))
  return {
    name: formName.value.trim(),
    version: formVersion.value.trim() || '1.0',
    taskType: formTaskType.value,
    description: formDesc.value.trim() || undefined,
    cases,
  }
}

async function handleSubmit(): Promise<void> {
  errorText.value = ''
  submitting.value = true
  try {
    const payload = buildPayload()
    const created = await importEvalDataset(payload)
    pushToast(t('评测集 {name} 已导入', { name: created.name }), 'success')
    emit('imported', created)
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
    width="660px"
    :title="t('导入黄金评测集')"
    :subtitle="t('支持直接粘贴/上传 JSON 或表单可视化建题。')"
    @close="emit('close')"
  >
    <form id="eval-import-form" class="drawer-form" @submit.prevent="handleSubmit">
      <div v-if="errorText" class="inline-alert inline-alert--danger" role="alert">
        <span>{{ errorText }}</span>
      </div>

      <UiSegmented
        v-model="mode"
        :options="[
          { value: 'json', label: t('JSON 快速导入') },
          { value: 'form', label: t('可视化表单构建') },
        ]"
      />

      <template v-if="mode === 'json'">
        <div class="button-row">
          <button
            type="button"
            class="btn btn--secondary btn--sm"
            @click="jsonText = SAMPLE_EVAL_DATASET_JSON"
          >
            {{ t('填充登录用例示例') }}
          </button>
          <label class="btn btn--secondary btn--sm">
            {{ t('选择 .json 文件') }}
            <input type="file" accept=".json,application/json" class="sr-only" @change="handleFileUpload" />
          </label>
        </div>
        <label class="form-field">
          <span class="form-label">{{ t('评测集 JSON') }}</span>
          <textarea v-model="jsonText" class="textarea mono" rows="16" spellcheck="false" />
        </label>
      </template>

      <template v-else>
        <div class="two-col">
          <label class="form-field">
            <span class="form-label">{{ t('评测集名称') }}</span>
            <input v-model="formName" class="input" type="text" placeholder="login-golden-set" />
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('版本') }}</span>
            <input v-model="formVersion" class="input mono" type="text" placeholder="1.0" />
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('任务类型') }}</span>
            <select v-model="formTaskType" class="select">
              <option value="TEST_CASE_GEN">TEST_CASE_GEN</option>
              <option value="FAILURE_TRIAGE">FAILURE_TRIAGE</option>
              <option value="AUTO_HEAL">AUTO_HEAL</option>
              <option value="RISK_GATE">RISK_GATE</option>
            </select>
          </label>
          <label class="form-field">
            <span class="form-label">{{ t('简介') }}</span>
            <input v-model="formDesc" class="input" type="text" placeholder="核心回归场景" />
          </label>
        </div>

        <div class="case-builder">
          <div class="form-label">
            <span>{{ t('题目列表') }}</span>
            <button
              type="button"
              class="btn btn--secondary btn--sm"
              @click="formCases.push(emptyCaseRow())"
            >
              + {{ t('新增题目') }}
            </button>
          </div>

          <div v-for="(row, idx) in formCases" :key="idx" class="case-card">
            <div class="two-col">
              <label class="form-field">
                <span class="form-label">caseKey</span>
                <input v-model="row.caseKey" class="input mono" type="text" />
              </label>
              <label class="form-field">
                <span class="form-label">{{ t('期望 Schema') }}</span>
                <select v-model="row.expectedSchema" class="select mono">
                  <option v-for="s in QA_SCHEMAS" :key="s.value" :value="s.value">
                    {{ s.label }}
                  </option>
                </select>
              </label>
            </div>
            <label class="form-field">
              <span class="form-label">{{ t('测试输入 Prompt') }}</span>
              <textarea v-model="row.prompt" class="textarea" rows="3" />
            </label>
            <div class="two-col">
              <label class="form-field">
                <span class="form-label">{{ t('必调工具（逗号分隔）') }}</span>
                <input v-model="row.requiredTools" class="input mono" type="text" placeholder="search_qa_knowledge" />
              </label>
              <label class="form-field">
                <span class="form-label">{{ t('禁调工具（逗号分隔）') }}</span>
                <input v-model="row.forbiddenTools" class="input mono" type="text" placeholder="send_notify" />
              </label>
            </div>
            <label class="form-field">
              <span class="form-label">{{ t('裁判评分细则 rubricJson（可选）') }}</span>
              <input v-model="row.rubricJson" class="input mono" type="text" />
            </label>
            <div v-if="formCases.length > 1" class="case-card__foot">
              <button
                type="button"
                class="btn btn--danger btn--sm"
                @click="formCases.splice(idx, 1)"
              >
                {{ t('移除此题') }}
              </button>
            </div>
          </div>
        </div>
      </template>
    </form>

    <template #footer>
      <UiButton variant="secondary" @click="emit('close')">{{ t('取消') }}</UiButton>
      <UiButton type="submit" form="eval-import-form" variant="primary" :loading="submitting">
        {{ t('确认导入') }}
      </UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.drawer-form,
.case-builder {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

.case-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.case-card__foot {
  display: flex;
  justify-content: flex-end;
}

@media (max-width: 639px) {
  .two-col {
    grid-template-columns: 1fr;
  }
}
</style>
