<script setup lang="ts">
import { computed } from 'vue'

export type IconName =
  | 'overview'
  | 'sessions'
  | 'agents'
  | 'personas'
  | 'tools'
  | 'memory'
  | 'refresh'
  | 'menu'
  | 'close'
  | 'copy'
  | 'check'
  | 'alert'
  | 'chevron-down'
  | 'chevron-right'
  | 'chevron-left'
  | 'arrow-right'
  | 'plus'
  | 'play'
  | 'pulse'
  | 'clock'
  | 'info'
  | 'search'
  | 'archive'
  | 'terminal'
  | 'send'
  | 'external'
  | 'language'
  | 'bell'
  | 'shield'
  | 'eval'
  | 'sun'
  | 'moon'
  | 'monitor'
  | 'command'
  | 'layers'
  | 'download'
  | 'upload'
  | 'trash'
  | 'eye'
  | 'lock'
  | 'spark'

const props = withDefaults(
  defineProps<{
    name: IconName
    size?: string | number
    label?: string
  }>(),
  {
    size: '1em',
    label: '',
  },
)

const paths: Record<IconName, string[]> = {
  overview: ['M4 4h6v6H4z', 'M14 4h6v6h-6z', 'M4 14h6v6H4z', 'M14 14h6v6h-6z'],
  sessions: ['M4 5h16v12H8l-4 4V5Z', 'M8 9h8', 'M8 13h5'],
  agents: [
    'M8 8h8a3 3 0 0 1 3 3v4a3 3 0 0 1-3 3H8a3 3 0 0 1-3-3v-4a3 3 0 0 1 3-3Z',
    'M12 4v4',
    'M9 13h.01',
    'M15 13h.01',
    'M9 18v2',
    'M15 18v2',
  ],
  personas: [
    'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z',
    'M5 20a7 7 0 0 1 14 0',
  ],
  tools: ['M14 6a4 4 0 0 0-4 4c0 .6.1 1.1.3 1.6L4 18l2 2 6.4-6.3c.5.2 1 .3 1.6.3a4 4 0 0 0 4-4l-2.3 2.3-2-2L14 6Z'],
  memory: [
    'M4 7c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3Z',
    'M4 7v5c0 1.7 3.6 3 8 3s8-1.3 8-3V7',
    'M4 12v5c0 1.7 3.6 3 8 3s8-1.3 8-3v-5',
  ],
  refresh: ['M20 11a8 8 0 1 0-2.3 6.7', 'M20 4v7h-7'],
  menu: ['M4 7h16', 'M4 12h16', 'M4 17h16'],
  close: ['M6 6l12 12', 'M18 6 6 18'],
  copy: ['M9 9h10v10H9z', 'M5 15H4V4h11v1'],
  check: ['M5 12l4 4L19 6'],
  alert: ['M12 3l9 17H3L12 3Z', 'M12 9v5', 'M12 17h.01'],
  'chevron-down': ['M6 9l6 6 6-6'],
  'chevron-right': ['M9 6l6 6-6 6'],
  'chevron-left': ['M15 6l-6 6 6 6'],
  'arrow-right': ['M5 12h14', 'M13 6l6 6-6 6'],
  plus: ['M12 5v14', 'M5 12h14'],
  play: ['M8 5v14l11-7L8 5Z'],
  pulse: ['M3 12h4l2-5 4 10 2-5h6'],
  clock: ['M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z', 'M12 7v5l3 2'],
  info: ['M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z', 'M12 11v5', 'M12 8h.01'],
  search: ['M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14Z', 'M16 16l4 4'],
  archive: ['M4 7h16v13H4z', 'M3 4h18v3H3z', 'M9 11h6'],
  terminal: ['M4 5h16v14H4z', 'M8 9l2 2-2 2', 'M13 14h3'],
  send: ['M21 3 10 14', 'M21 3l-7 18-4-7-7-4 18-7Z'],
  external: ['M14 4h6v6', 'M20 4l-9 9', 'M19 13v6H5V5h6'],
  language: [
    'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z',
    'M3.5 9h17',
    'M3.5 15h17',
    'M12 3c2.4 2.4 3.6 5.4 3.6 9s-1.2 6.6-3.6 9c-2.4-2.4-3.6-5.4-3.6-9S9.6 5.4 12 3Z',
  ],
  bell: ['M12 3a5 5 0 0 0-5 5v4l-2 3h14l-2-3V8a5 5 0 0 0-5-5Z', 'M10 19a2 2 0 0 0 4 0'],
  shield: ['M12 3 5 6v6c0 4 3 7 7 9 4-2 7-5 7-9V6l-7-3Z', 'M9 12l2 2 4-4'],
  eval: [
    'M9 5H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-3',
    'M9 3h6v4H9z',
    'M9 13l2 2 4-4',
  ],
  sun: [
    'M12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z',
    'M12 2v2',
    'M12 20v2',
    'M4.9 4.9l1.4 1.4',
    'M17.7 17.7l1.4 1.4',
    'M2 12h2',
    'M20 12h2',
    'M4.9 19.1l1.4-1.4',
    'M17.7 6.3l1.4-1.4',
  ],
  moon: ['M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5Z'],
  monitor: ['M3 5h18v12H3z', 'M8 21h8', 'M12 17v4'],
  command: [
    'M7 7a2 2 0 1 1 2 2H7V7Z',
    'M17 7a2 2 0 1 0-2 2h2V7Z',
    'M7 17a2 2 0 1 0 2-2H7v2Z',
    'M17 17a2 2 0 1 1-2-2h2v2Z',
    'M9 9h6v6H9z',
  ],
  layers: ['M12 3 3 8l9 5 9-5-9-5Z', 'M3 13l9 5 9-5', 'M3 17.5l9 5 9-5'],
  download: ['M12 4v11', 'M8 11l4 4 4-4', 'M4 19h16'],
  upload: ['M12 15V4', 'M8 8l4-4 4 4', 'M4 19h16'],
  trash: ['M4 7h16', 'M9 7V4h6v3', 'M6 7l1 13h10l1-13'],
  eye: ['M2 12s4-6 10-6 10 6 10 6-4 6-10 6-10-6-10-6Z', 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6Z'],
  lock: ['M6 11h12v9H6z', 'M8 11V8a4 4 0 0 1 8 0v3'],
  spark: ['M12 3l2.2 6.8L21 12l-6.8 2.2L12 21l-2.2-6.8L3 12l6.8-2.2L12 3Z'],
}

function normalizeSize(value: string | number): string {
  if (typeof value === 'number') {
    return `${value}px`
  }
  const trimmed = value.trim()
  return /^-?\d+(\.\d+)?$/.test(trimmed) ? `${trimmed}px` : trimmed
}

const style = computed(() => ({
  '--od-icon-size': normalizeSize(props.size),
}))
</script>

<template>
  <svg
    class="od-icon"
    viewBox="0 0 24 24"
    :style="style"
    :role="label ? 'img' : undefined"
    :aria-label="label || undefined"
    :aria-hidden="label ? undefined : 'true'"
  >
    <path v-for="path in paths[name]" :key="path" :d="path" />
  </svg>
</template>
