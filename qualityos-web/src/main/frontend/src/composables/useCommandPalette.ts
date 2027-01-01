import { ref } from 'vue'

export interface CommandItem {
  id: string
  group: 'navigation' | 'theme' | 'actions'
  title: string
  subtitle?: string
  keywords: string[]
  shortcut?: string
  run: () => void | Promise<void>
}

export const commandPaletteOpen = ref(false)

export function openCommandPalette(): void {
  commandPaletteOpen.value = true
}

export function closeCommandPalette(): void {
  commandPaletteOpen.value = false
}

export function toggleCommandPalette(): void {
  commandPaletteOpen.value = !commandPaletteOpen.value
}

export function filterCommands(commands: CommandItem[], query: string): CommandItem[] {
  const needle = query.trim().toLowerCase()
  if (!needle) {
    return commands
  }
  return commands.filter((item) => {
    const hay = [item.title, item.subtitle ?? '', ...item.keywords].join(' ').toLowerCase()
    return hay.includes(needle)
  })
}
