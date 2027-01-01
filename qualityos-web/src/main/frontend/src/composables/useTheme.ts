import { computed, ref } from 'vue'

export type ThemePreference = 'light' | 'dark' | 'system'
export type ResolvedTheme = 'light' | 'dark'

export const THEME_STORAGE_KEY = 'qualityos.theme'

function readStoredPreference(): ThemePreference {
  try {
    const raw = window.localStorage.getItem(THEME_STORAGE_KEY)
    if (raw === 'light' || raw === 'dark' || raw === 'system') {
      return raw
    }
  } catch {
    // 隐私模式回落默认浅色
  }
  return 'light'
}

function readSystemTheme(): ResolvedTheme {
  if (typeof window !== 'undefined' && window.matchMedia) {
    return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
  }
  return 'light'
}

export function resolveTheme(pref: ThemePreference, systemDark: boolean): ResolvedTheme {
  if (pref === 'system') {
    return systemDark ? 'dark' : 'light'
  }
  return pref
}

const preference = ref<ThemePreference>(
  typeof window === 'undefined' ? 'light' : readStoredPreference(),
)
const systemTheme = ref<ResolvedTheme>(typeof window === 'undefined' ? 'light' : readSystemTheme())

const resolvedTheme = computed<ResolvedTheme>(() =>
  resolveTheme(preference.value, systemTheme.value === 'dark'),
)

function applyToDom(theme: ResolvedTheme): void {
  if (typeof document === 'undefined') return
  document.documentElement.dataset.theme = theme
  document.documentElement.style.colorScheme = theme
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) {
    meta.setAttribute('content', theme === 'dark' ? '#0e131f' : '#f7f9fc')
  }
}

let initialized = false

export function initTheme(): void {
  if (initialized || typeof window === 'undefined') return
  initialized = true
  applyToDom(resolvedTheme.value)
  if (window.matchMedia) {
    const media = window.matchMedia('(prefers-color-scheme: dark)')
    media.addEventListener('change', (event) => {
      systemTheme.value = event.matches ? 'dark' : 'light'
      applyToDom(resolvedTheme.value)
    })
  }
}

export function setThemePreference(next: ThemePreference): void {
  preference.value = next
  try {
    window.localStorage.setItem(THEME_STORAGE_KEY, next)
  } catch {
    // 忽略存储不可用
  }
  applyToDom(resolvedTheme.value)
}

export function cycleTheme(): void {
  const order: ThemePreference[] = ['light', 'dark', 'system']
  const idx = order.indexOf(preference.value)
  setThemePreference(order[(idx + 1) % order.length] ?? 'light')
}

export function useTheme() {
  initTheme()
  return {
    preference,
    resolvedTheme,
    setThemePreference,
    cycleTheme,
  }
}
