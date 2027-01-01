<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppIcon from './AppIcon.vue'
import {
  closeCommandPalette,
  commandPaletteOpen,
  filterCommands,
  toggleCommandPalette,
  type CommandItem,
} from '../composables/useCommandPalette'
import { t } from '../i18n'

const props = defineProps<{
  commands: CommandItem[]
}>()

const query = ref('')
const activeIndex = ref(0)
const inputRef = ref<HTMLInputElement | null>(null)

const filtered = computed(() => filterCommands(props.commands, query.value))

watch(filtered, () => {
  activeIndex.value = 0
})

watch(commandPaletteOpen, async (open) => {
  if (open) {
    query.value = ''
    activeIndex.value = 0
    await nextTick()
    inputRef.value?.focus()
  }
})

function execute(item: CommandItem): void {
  closeCommandPalette()
  void item.run()
}

function handlePaletteKey(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.preventDefault()
    closeCommandPalette()
    return
  }
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    if (filtered.value.length > 0) {
      activeIndex.value = (activeIndex.value + 1) % filtered.value.length
    }
    return
  }
  if (event.key === 'ArrowUp') {
    event.preventDefault()
    if (filtered.value.length > 0) {
      activeIndex.value =
        (activeIndex.value - 1 + filtered.value.length) % filtered.value.length
    }
    return
  }
  if (event.key === 'Enter') {
    event.preventDefault()
    const target = filtered.value[activeIndex.value]
    if (target) {
      execute(target)
    }
  }
}

function handleGlobalKeydown(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    toggleCommandPalette()
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
})
</script>

<template>
  <Teleport to="body">
    <div v-if="commandPaletteOpen" class="palette-root" role="presentation">
      <div class="palette-scrim" aria-hidden="true" @click="closeCommandPalette" />
      <section
        class="palette"
        role="dialog"
        aria-modal="true"
        :aria-label="t('快速命令面板')"
        @keydown="handlePaletteKey"
      >
        <div class="palette__search">
          <AppIcon name="search" size="16" class="palette__icon" />
          <input
            ref="inputRef"
            v-model="query"
            type="text"
            class="palette__input"
            :placeholder="t('输入页面名称、工作流、评测或切换主题...')"
          />
          <kbd class="palette__kbd mono">ESC</kbd>
        </div>

        <ul v-if="filtered.length > 0" class="palette__list" role="listbox">
          <li
            v-for="(item, idx) in filtered"
            :key="item.id"
            role="option"
            :aria-selected="idx === activeIndex"
          >
            <button
              type="button"
              class="palette__item"
              :class="{ 'is-active': idx === activeIndex }"
              @mouseenter="activeIndex = idx"
              @click="execute(item)"
            >
              <span class="palette__item-main">
                <span class="palette__item-title">{{ item.title }}</span>
                <span v-if="item.subtitle" class="palette__item-sub">{{ item.subtitle }}</span>
              </span>
              <span v-if="item.shortcut" class="palette__kbd mono">{{ item.shortcut }}</span>
            </button>
          </li>
        </ul>
        <div v-else class="palette__empty">
          {{ t('未找到匹配命令') }}
        </div>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.palette-root {
  position: fixed;
  z-index: var(--z-palette);
  inset: 0;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 12vh var(--space-4) var(--space-4);
}

.palette-scrim {
  position: fixed;
  inset: 0;
  background: var(--qos-scrim);
}

.palette {
  position: relative;
  z-index: 1;
  width: min(560px, 100%);
  overflow: hidden;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-lg);
  background: var(--qos-surface-1);
  box-shadow: var(--qos-shadow-popover);
}

.palette__search {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--qos-border-default);
}

.palette__icon {
  color: var(--qos-text-muted);
}

.palette__input {
  flex: 1 1 auto;
  min-width: 0;
  border: 0;
  background: transparent;
  color: var(--qos-text-primary);
  font-size: var(--fs-14);
  outline: none;
}

.palette__input::placeholder {
  color: var(--qos-text-muted);
}

.palette__kbd {
  padding: 2px 6px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-xs);
  background: var(--qos-surface-2);
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.palette__list {
  max-height: 360px;
  overflow-y: auto;
  padding: var(--space-2);
}

.palette__item {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 10px 12px;
  border-radius: var(--qos-radius-sm);
  background: transparent;
  color: var(--qos-text-primary);
  cursor: pointer;
  text-align: left;
}

.palette__item.is-active {
  background: var(--qos-brand-soft);
  color: var(--qos-brand);
}

.palette__item-main {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
}

.palette__item-title {
  font-size: var(--fs-13);
  font-weight: 500;
}

.palette__item-sub {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.palette__empty {
  padding: var(--space-6);
  color: var(--qos-text-muted);
  font-size: var(--fs-13);
  text-align: center;
}
</style>
