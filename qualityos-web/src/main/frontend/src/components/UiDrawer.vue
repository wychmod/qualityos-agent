<script setup lang="ts">
import { onBeforeUnmount, watch } from 'vue'
import AppIcon from './AppIcon.vue'
import { t } from '../i18n'

const props = withDefaults(
  defineProps<{
    open: boolean
    title: string
    subtitle?: string
    width?: string
  }>(),
  {
    subtitle: '',
    width: '560px',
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
    <div v-if="open" class="ui-drawer-root" role="presentation">
      <div class="ui-drawer-scrim" aria-hidden="true" @click="emit('close')" />
      <section
        class="ui-drawer"
        role="dialog"
        aria-modal="true"
        :aria-label="title"
        :style="{ width: `min(${width}, calc(100vw - 24px))` }"
      >
        <header class="ui-drawer__head">
          <div class="ui-drawer__titles">
            <h2 class="ui-drawer__title">{{ title }}</h2>
            <p v-if="subtitle" class="ui-drawer__subtitle">{{ subtitle }}</p>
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

        <div class="ui-drawer__body">
          <slot />
        </div>

        <footer v-if="$slots.footer" class="ui-drawer__footer">
          <slot name="footer" />
        </footer>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.ui-drawer-root {
  position: fixed;
  z-index: var(--z-drawer);
  inset: 0;
  display: flex;
  justify-content: flex-end;
}

.ui-drawer-scrim {
  position: fixed;
  inset: 0;
  background: var(--qos-scrim);
}

.ui-drawer {
  position: relative;
  z-index: 1;
  display: flex;
  height: 100vh;
  flex-direction: column;
  border-left: 1px solid var(--qos-border-default);
  background: var(--qos-surface-1);
  color: var(--qos-text-primary);
  box-shadow: var(--qos-shadow-drawer);
}

.ui-drawer__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-5);
  border-bottom: 1px solid var(--qos-border-default);
}

.ui-drawer__titles {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
}

.ui-drawer__title {
  color: var(--qos-text-primary);
  font-size: var(--fs-16);
  font-weight: 600;
  line-height: var(--lh-24);
}

.ui-drawer__subtitle {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.ui-drawer__body {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: var(--space-5);
}

.ui-drawer__footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-2);
  padding: var(--space-4) var(--space-5);
  border-top: 1px solid var(--qos-border-default);
  background: var(--qos-surface-1);
}
</style>
