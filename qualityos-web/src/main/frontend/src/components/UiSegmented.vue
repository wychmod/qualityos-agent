<script setup lang="ts">
export interface SegmentedOption {
  value: string
  label: string
  badge?: string | number
}

defineProps<{
  modelValue: string
  options: SegmentedOption[]
  ariaLabel?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()
</script>

<template>
  <div class="ui-segmented" role="tablist" :aria-label="ariaLabel">
    <button
      v-for="opt in options"
      :key="opt.value"
      type="button"
      role="tab"
      class="ui-segmented__item"
      :class="{ 'is-active': modelValue === opt.value }"
      :aria-selected="modelValue === opt.value"
      @click="emit('update:modelValue', opt.value)"
    >
      <span>{{ opt.label }}</span>
      <span v-if="opt.badge !== undefined && opt.badge !== ''" class="ui-segmented__badge tabular">
        {{ opt.badge }}
      </span>
    </button>
  </div>
</template>

<style scoped>
.ui-segmented {
  display: inline-flex;
  max-width: 100%;
  flex-wrap: wrap;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-2);
}

.ui-segmented__item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 28px;
  padding: 0 12px;
  border-radius: var(--qos-radius-xs);
  background: transparent;
  color: var(--qos-text-secondary);
  cursor: pointer;
  font-size: var(--fs-13);
  font-weight: 500;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.ui-segmented__item:hover:not(.is-active) {
  color: var(--qos-text-primary);
}

.ui-segmented__item.is-active {
  background: var(--qos-surface-1);
  color: var(--qos-text-primary);
  box-shadow: var(--qos-shadow-card);
}

.ui-segmented__badge {
  padding: 0 6px;
  border-radius: var(--qos-radius-pill);
  background: var(--qos-surface-2);
  color: var(--qos-text-muted);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
}
</style>
