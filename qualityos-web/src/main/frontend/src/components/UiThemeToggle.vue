<script setup lang="ts">
import { computed } from 'vue'
import AppIcon, { type IconName } from './AppIcon.vue'
import { useTheme } from '../composables/useTheme'
import { t } from '../i18n'

const { preference, cycleTheme } = useTheme()

const iconName = computed<IconName>(() => {
  if (preference.value === 'dark') return 'moon'
  if (preference.value === 'system') return 'monitor'
  return 'sun'
})

const title = computed(() => {
  if (preference.value === 'dark') return t('当前主题：深色（点击切换）')
  if (preference.value === 'system') return t('当前主题：跟随系统（点击切换）')
  return t('当前主题：浅色（点击切换）')
})
</script>

<template>
  <button
    type="button"
    class="icon-button theme-toggle"
    :aria-label="title"
    :title="title"
    :data-theme-pref="preference"
    @click="cycleTheme"
  >
    <AppIcon :name="iconName" size="15" />
  </button>
</template>

<style scoped>
.theme-toggle {
  border: 1px solid var(--qos-border-default);
  background: var(--qos-surface-1);
}
</style>
