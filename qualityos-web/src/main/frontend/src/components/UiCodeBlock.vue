<script setup lang="ts">
import { computed, ref } from 'vue'
import CopyButton from './CopyButton.vue'
import { t } from '../i18n'

const props = withDefaults(
  defineProps<{
    code: string
    label?: string
    formatJson?: boolean
    maxHeight?: string
  }>(),
  {
    label: 'JSON',
    formatJson: false,
    maxHeight: '360px',
  },
)

const collapsed = ref(false)

const formatted = computed(() => {
  if (!props.formatJson) return props.code
  try {
    return JSON.stringify(JSON.parse(props.code), null, 2)
  } catch {
    return props.code
  }
})
</script>

<template>
  <div class="ui-code">
    <div class="ui-code__head">
      <span class="ui-code__label mono">{{ label }}</span>
      <div class="ui-code__actions">
        <button type="button" class="btn btn--ghost btn--sm" @click="collapsed = !collapsed">
          {{ collapsed ? t('展开') : t('收起') }}
        </button>
        <CopyButton :value="formatted" :label="t('复制')" />
      </div>
    </div>
    <pre v-if="!collapsed" class="ui-code__pre mono" :style="{ maxHeight }">{{ formatted }}</pre>
  </div>
</template>

<style scoped>
.ui-code {
  overflow: hidden;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-md);
  background: var(--qos-surface-2);
}

.ui-code__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding: 6px var(--space-3);
  border-bottom: 1px solid var(--qos-border-default);
  background: var(--qos-surface-1);
}

.ui-code__label {
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  font-weight: 500;
}

.ui-code__actions {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
}

.ui-code__pre {
  margin: 0;
  overflow: auto;
  padding: var(--space-3);
  color: var(--qos-text-primary);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
