<script setup lang="ts">
import { computed } from 'vue'

export type StatusTone = 'success' | 'failure' | 'warning' | 'neutral' | 'accent' | 'ai' | 'info'

const props = withDefaults(
  defineProps<{
    label: string
    tone?: StatusTone
  }>(),
  {
    tone: 'neutral',
  },
)

const toneClass = computed(() => `status-chip--${props.tone}`)
</script>

<template>
  <span class="status-chip" :class="toneClass" role="status">
    <span class="status-dot" aria-hidden="true" />
    <span>{{ label }}</span>
  </span>
</template>

<style scoped>
.status-chip {
  display: inline-flex;
  align-items: center;
  max-width: 100%;
  gap: 6px;
  padding: 2px 10px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-pill);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  font-weight: 500;
  line-height: var(--lh-18);
  white-space: nowrap;
}

.status-chip--success {
  border-color: var(--qos-signal-pass-border);
  background: var(--qos-signal-pass-soft);
  color: var(--qos-signal-pass);
}

.status-chip--failure {
  border-color: var(--qos-signal-fail-border);
  background: var(--qos-signal-fail-soft);
  color: var(--qos-signal-fail);
}

.status-chip--warning {
  border-color: var(--qos-signal-warn-border);
  background: var(--qos-signal-warn-soft);
  color: var(--qos-signal-warn);
}

.status-chip--accent {
  border-color: var(--qos-brand-border);
  background: var(--qos-brand-soft);
  color: var(--qos-brand);
}

.status-chip--ai {
  border-color: var(--qos-signal-ai-border);
  background: var(--qos-signal-ai-soft);
  color: var(--qos-signal-ai);
}

.status-chip--info {
  border-color: var(--qos-signal-info-border);
  background: var(--qos-signal-info-soft);
  color: var(--qos-signal-info);
}

.status-chip--neutral {
  color: var(--qos-text-secondary);
}
</style>
