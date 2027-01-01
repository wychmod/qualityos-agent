<script setup lang="ts">
import { onBeforeUnmount, watch } from 'vue'
import AppIcon from './AppIcon.vue'
import { t } from '../i18n'

const props = withDefaults(
  defineProps<{
    open: boolean
    title: string
    subtitle?: string
    maxWidth?: string
  }>(),
  {
    subtitle: '',
    maxWidth: '720px',
  },
)

const emit = defineEmits<{
  close: []
}>()

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && props.open) {
    emit('close')
  }
}

watch(
  () => props.open,
  (isOpen) => {
    if (typeof window === 'undefined') return
    if (isOpen) {
      window.addEventListener('keydown', onKeydown)
    } else {
      window.removeEventListener('keydown', onKeydown)
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', onKeydown)
  }
})
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="ui-modal-root" role="presentation">
      <div class="ui-modal-scrim" aria-hidden="true" @click="emit('close')" />
      <section
        class="ui-modal"
        role="dialog"
        aria-modal="true"
        :aria-label="title"
        :style="{ width: `min(${maxWidth}, calc(100vw - 32px))` }"
      >
        <header class="ui-modal__head">
          <div class="ui-modal__titles">
            <h2 class="ui-modal__title">{{ title }}</h2>
            <p v-if="subtitle" class="ui-modal__subtitle">{{ subtitle }}</p>
          </div>
          <button
            type="button"
            class="icon-button"
            :aria-label="t('关闭')"
            @click="emit('close')"
          >
            <AppIcon name="close" size="16" />
          </button>
        </header>
        <div class="ui-modal__body">
          <slot />
        </div>
        <footer v-if="$slots.footer" class="ui-modal__footer">
          <slot name="footer" />
        </footer>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.ui-modal-root {
  position: fixed;
  z-index: var(--z-drawer);
  inset: 0;
  display: grid;
  padding: var(--space-4);
  place-items: center;
}

.ui-modal-scrim {
  position: fixed;
  inset: 0;
  background: var(--qos-scrim);
}

.ui-modal {
  position: relative;
  z-index: 1;
  display: flex;
  max-height: calc(100vh - 48px);
  flex-direction: column;
  overflow: hidden;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-lg);
  background: var(--qos-surface-1);
  color: var(--qos-text-primary);
  box-shadow: var(--qos-shadow-popover);
}

.ui-modal__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-5);
  border-bottom: 1px solid var(--qos-border-default);
}

.ui-modal__titles {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
}

.ui-modal__title {
  font-size: var(--fs-16);
  font-weight: 600;
  line-height: var(--lh-24);
}

.ui-modal__subtitle {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.ui-modal__body {
  flex: 1 1 auto;
  overflow: auto;
  padding: var(--space-5);
}

.ui-modal__footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-2);
  padding: var(--space-4) var(--space-5);
  border-top: 1px solid var(--qos-border-default);
}
</style>
