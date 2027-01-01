<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import UiButton from './UiButton.vue'
import UiDrawer from './UiDrawer.vue'
import {
  startEvalRun,
  type EvalDatasetView,
  type EvalRunDetailView,
  type EvalRunView,
} from '../api/evals'
import { listWorkflowDefinitions } from '../api/workflows'
import { normalizeError } from '../api/client'
import { loadProfiles, profiles } from '../composables/useProfiles'
import { pushToast } from '../composables/useUiFeedback'
import { t } from '../i18n'

const props = defineProps<{
  open: boolean
  datasets: EvalDatasetView[]
  runs: EvalRunView[]
  initialDatasetId?: string
}>()

const emit = defineEmits<{
  close: []
  completed: [detail: EvalRunDetailView]
}>()

const workflowNames = ref<string[]>([])

const datasetId = ref('')
const targetType = ref<'AGENT' | 'WORKFLOW'>('AGENT')
const targetName = ref('')
const baselineEvalRunId = ref('')
const judgeProfile = ref('')
const maxTotalTokens = ref('')
const submitting = ref(false)
const errorText = ref('')

const candidateTargets = computed<string[]>(() => {
  if (targetType.value === 'WORKFLOW') {
    return workflowNames.value
  }
  return profiles.value.map((p) => p.name)
})

const baselineCandidates = computed<EvalRunView[]>(() =>
  props.runs.filter((r) => !datasetId.value || r.datasetId === datasetId.value),
)

watch(
  () => props.open,
  async (isOpen) => {
    if (!isOpen) return
    errorText.value = ''
    datasetId.value = props.initialDatasetId || props.datasets[0]?.datasetId || ''
    baselineEvalRunId.value = ''
    maxTotalTokens.value = ''
    await Promise.allSettled([
      loadProfiles(),
      listWorkflowDefinitions().then((defs) => {
        workflowNames.value = defs.map((d) => d.name)
      }),
    ])
    if (!targetName.value) {
      targetName.value = candidateTargets.value[0] ?? ''
    }
  },
)

watch(targetType, () => {
  targetName.value = candidateTargets.value[0] ?? ''
})

async function handleSubmit(): Promise<void> {
  if (!datasetId.value) {
    errorText.value = t('请选择评测集')
    return
  }
  if (!targetName.value.trim()) {
    errorText.value = t('请填写或选择被测目标名称')
    return
  }
  errorText.value = ''
  submitting.value = true
  try {
    const budget = maxTotalTokens.value.trim() ? Number(maxTotalTokens.value.trim()) : null
    const detail = await startEvalRun({
      datasetId: datasetId.value,
      targetType: targetType.value,
      targetName: targetName.value.trim(),
      baselineEvalRunId: baselineEvalRunId.value || null,
      judgeProfile: judgeProfile.value.trim() || null,
      maxTotalTokens: budget && Number.isFinite(budget) && budget > 0 ? budget : null,
    })
    pushToast(
      t('评测完成：{status}', { status: detail.run.gateStatus }),
      detail.run.gateStatus === 'GATE_PASSED' ? 'success' : 'error',
    )
    emit('completed', detail)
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
    :title="t('发起持久化评测')"
    :subtitle="t('在 RunMode.EVAL 隔离沙箱内重放黄金题库，执行确定性断言、可选 AI 裁判与基线回归门禁。')"
    @close="emit('close')"
  >
    <form id="eval-start-form" class="drawer-form" @submit.prevent="handleSubmit">
      <div v-if="errorText" class="inline-alert inline-alert--danger" role="alert">
        <span>{{ errorText }}</span>
      </div>

      <label class="form-field">
        <span class="form-label">{{ t('评测集 (Dataset)') }}</span>
        <select v-model="datasetId" class="select">
          <option v-for="ds in datasets" :key="ds.datasetId" :value="ds.datasetId">
            {{ ds.name }} (v{{ ds.version }} · {{ ds.taskType }})
          </option>
        </select>
      </label>

      <div class="two-col">
        <label class="form-field">
          <span class="form-label">{{ t('被测目标类型') }}</span>
          <select v-model="targetType" class="select">
            <option value="AGENT">AGENT</option>
            <option value="WORKFLOW">WORKFLOW</option>
          </select>
        </label>

        <label class="form-field">
          <span class="form-label">{{ t('被测目标名称') }}</span>
          <input
            v-model="targetName"
            list="eval-target-options"
            class="input mono"
            type="text"
            placeholder="qa-case-author"
          />
          <datalist id="eval-target-options">
            <option v-for="item in candidateTargets" :key="item" :value="item" />
          </datalist>
        </label>
      </div>

      <label class="form-field">
        <span class="form-label">{{ t('对比基线运行（可选）') }}</span>
        <select v-model="baselineEvalRunId" class="select mono">
          <option value="">{{ t('不对比基线（首次基线运行）') }}</option>
          <option v-for="run in baselineCandidates" :key="run.evalRunId" :value="run.evalRunId">
            {{ run.evalRunId }} · {{ (run.passRate * 100).toFixed(1) }}% · {{ run.gateStatus }}
          </option>
        </select>
      </label>

      <label class="form-field">
        <span class="form-label">{{ t('AI 裁判 Profile（可选）') }}</span>
        <input
          v-model="judgeProfile"
          list="eval-judge-options"
          class="input mono"
          type="text"
          :placeholder="t('留空则跳过 LLM 裁判（零额外裁判费用）')"
        />
        <datalist id="eval-judge-options">
          <option v-for="p in profiles" :key="p.name" :value="p.name" />
        </datalist>
        <span class="field-help">
          {{
            judgeProfile.trim()
              ? t('将调用 {name}（零工具 + eval.judge_score.v1 约束）按 rubric 打分。', {
                  name: judgeProfile.trim(),
                })
              : t('未指定裁判角色：仅跑确定性审计打分，裁判状态记为 SKIPPED（0 次裁判模型调用）。')
          }}
        </span>
      </label>

      <label class="form-field">
        <span class="form-label">{{ t('总 Token 预算上限（可选）') }}</span>
        <input
          v-model="maxTotalTokens"
          class="input mono"
          type="number"
          min="1"
          placeholder="50000"
        />
      </label>
    </form>

    <template #footer>
      <UiButton variant="secondary" @click="emit('close')">{{ t('取消') }}</UiButton>
      <UiButton type="submit" form="eval-start-form" variant="primary" :loading="submitting">
        {{ submitting ? t('评测运行中...') : t('启动评测') }}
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
