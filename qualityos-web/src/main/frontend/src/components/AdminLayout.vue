<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import AppIcon, { type IconName } from './AppIcon.vue'
import DiagnosticDrawer from './DiagnosticDrawer.vue'
import ToastStack from './ToastStack.vue'
import UiCommandPalette from './UiCommandPalette.vue'
import UiThemeToggle from './UiThemeToggle.vue'
import { openCommandPalette, type CommandItem } from '../composables/useCommandPalette'
import { setThemePreference } from '../composables/useTheme'
import { signalRefresh } from '../composables/useRefreshSignal'
import {
  healthState,
  lastRefreshedAt,
  refreshHealthOnly,
  refreshSystem,
  systemInfo,
} from '../composables/useSystemStatus'
import { pushToast, reportError } from '../composables/useUiFeedback'
import { locale, t, toggleLocale } from '../i18n'
import {
  authUnauthorized,
  bearerToken,
  projectId,
  setBearerToken,
  setProjectId,
  setTargetEnv,
  targetEnv,
} from '../api/client'
import { formatClock } from '../utils/format'

interface NavItem {
  label: string
  path: string
  icon: IconName
}

interface NavGroup {
  id: string
  label: string
  items: NavItem[]
}

interface ScopeEntry {
  projectId: string
  env: string
}

const SIDEBAR_COLLAPSED_KEY = 'qualityos.sidebar.collapsed'
const RECENT_SCOPES_KEY = 'qualityos.recent.scopes'

function readCollapsed(): boolean {
  try {
    return window.localStorage.getItem(SIDEBAR_COLLAPSED_KEY) === 'true'
  } catch {
    return false
  }
}

function readRecentScopes(): ScopeEntry[] {
  try {
    const raw = window.localStorage.getItem(RECENT_SCOPES_KEY)
    if (!raw) return []
    const parsed = JSON.parse(raw) as unknown
    if (!Array.isArray(parsed)) return []
    return parsed
      .filter(
        (item): item is ScopeEntry =>
          typeof item === 'object' &&
          item !== null &&
          typeof (item as ScopeEntry).projectId === 'string' &&
          typeof (item as ScopeEntry).env === 'string',
      )
      .slice(0, 5)
  } catch {
    return []
  }
}

const navGroups = computed<NavGroup[]>(() => [
  {
    id: 'workspace',
    label: t('工作台'),
    items: [
      { label: t('总览'), path: '/', icon: 'overview' },
      { label: t('会话'), path: '/sessions', icon: 'sessions' },
    ],
  },
  {
    id: 'qa-pipeline',
    label: t('测开流水线'),
    items: [
      { label: t('工作流'), path: '/workflows', icon: 'play' },
      { label: t('评测中心'), path: '/evals', icon: 'eval' },
      { label: t('知识库'), path: '/knowledge', icon: 'archive' },
    ],
  },
  {
    id: 'agent-capabilities',
    label: t('智能体与能力'),
    items: [
      { label: 'Agents', path: '/agents', icon: 'agents' },
      { label: t('人格库'), path: '/personas', icon: 'personas' },
      { label: t('工具'), path: '/tools', icon: 'tools' },
      { label: t('记忆'), path: '/memory', icon: 'memory' },
    ],
  },
  {
    id: 'governance',
    label: t('治理与观测'),
    items: [
      { label: t('运行详情'), path: '/operations', icon: 'pulse' },
      { label: t('审计查询'), path: '/audit', icon: 'search' },
      { label: t('沙箱白名单'), path: '/sandbox-whitelist', icon: 'shield' },
      { label: t('Hook 规则'), path: '/hooks', icon: 'terminal' },
      { label: t('定时任务'), path: '/schedules', icon: 'clock' },
      { label: t('通知渠道'), path: '/notify-channels', icon: 'bell' },
    ],
  },
])

const route = useRoute()
const router = useRouter()
const sidebarOpen = ref(false)
const sidebarCollapsed = ref(typeof window === 'undefined' ? false : readCollapsed())
const refreshing = ref(false)
const menuButton = ref<HTMLButtonElement | null>(null)
const sidebar = ref<HTMLElement | null>(null)

const scopePopoverOpen = ref(false)
const authPopoverOpen = ref(false)
const showTokenPlain = ref(false)
const tokenDraft = ref(bearerToken())
const activeTokenSet = ref(bearerToken().length > 0)
const projectDraft = ref(projectId())
const envDraft = ref(targetEnv())
const activeProject = ref(projectId())
const activeEnv = ref(targetEnv())
const recentScopes = ref<ScopeEntry[]>(typeof window === 'undefined' ? [] : readRecentScopes())

function persistRecentScope(nextProject: string, nextEnv: string): void {
  const deduped = [
    { projectId: nextProject, env: nextEnv },
    ...recentScopes.value.filter(
      (item) => !(item.projectId === nextProject && item.env === nextEnv),
    ),
  ].slice(0, 5)
  recentScopes.value = deduped
  try {
    window.localStorage.setItem(RECENT_SCOPES_KEY, JSON.stringify(deduped))
  } catch {
    // 忽略存储限制
  }
}

function applyProjectScope(): void {
  const projectOk = setProjectId(projectDraft.value)
  const envOk = setTargetEnv(envDraft.value)
  activeProject.value = projectId()
  activeEnv.value = targetEnv()
  projectDraft.value = activeProject.value
  envDraft.value = activeEnv.value
  if (!projectOk || !envOk) {
    pushToast(t('项目或环境标识格式非法（仅允许小写字母、数字、_ 和 -，长度 1~64）'), 'error')
    return
  }
  persistRecentScope(activeProject.value, activeEnv.value)
  scopePopoverOpen.value = false
  signalRefresh()
  pushToast(t('已切换上下文至 {scope}', { scope: `${activeProject.value} / ${activeEnv.value}` }), 'success')
}

function pickRecentScope(entry: ScopeEntry): void {
  projectDraft.value = entry.projectId
  envDraft.value = entry.env
  applyProjectScope()
}

function saveBearerToken(): void {
  setBearerToken(tokenDraft.value)
  activeTokenSet.value = bearerToken().length > 0
  authUnauthorized.value = false
  authPopoverOpen.value = false
  signalRefresh()
  void refreshLayoutStatus()
  pushToast(activeTokenSet.value ? t('访问令牌已保存') : t('已清空访问令牌'), 'success')
}

function clearBearerToken(): void {
  tokenDraft.value = ''
  saveBearerToken()
}

function toggleSidebarCollapsed(): void {
  sidebarCollapsed.value = !sidebarCollapsed.value
  try {
    window.localStorage.setItem(SIDEBAR_COLLAPSED_KEY, String(sidebarCollapsed.value))
  } catch {
    // 忽略存储限制
  }
}

const onDiagnosticsRoute = computed(() => route.name === 'agent-diagnostics')

const currentTitle = computed(() =>
  typeof route.meta.title === 'string' ? t(route.meta.title) : t('控制台'),
)

const currentGroupTitle = computed(() => {
  for (const group of navGroups.value) {
    if (group.items.some((item) => isActive(item.path))) {
      return group.label
    }
  }
  return t('工作台')
})

const versionText = computed(() =>
  systemInfo.value?.version ? `v${systemInfo.value.version}` : 'v0.2.0',
)

const healthLabel = computed(() => {
  switch (healthState.value) {
    case 'checking':
      return t('检查中')
    case 'ok':
      return t('运行正常')
    case 'down':
      return t('后端离线')
    default:
      return t('待探测')
  }
})

const authStatusTone = computed<'ok' | 'warn'>(() =>
  !authUnauthorized.value && activeTokenSet.value ? 'ok' : 'warn',
)

const authStatusLabel = computed(() => {
  if (authUnauthorized.value) return t('需要鉴权')
  return activeTokenSet.value ? t('已鉴权') : t('未设令牌')
})

const lastRefreshTitle = computed(() =>
  systemInfo.value
    ? t('最后刷新 {time}', { time: formatClock(lastRefreshedAt.value) })
    : t('刷新系统状态'),
)

const switchLabel = computed(() => (locale.value === 'zh' ? 'EN' : '中'))
const switchTitle = computed(() => t('切换语言'))

const paletteCommands = computed<CommandItem[]>(() => {
  const navCommands: CommandItem[] = navGroups.value.flatMap((group) =>
    group.items.map((item) => ({
      id: `nav:${item.path}`,
      group: 'navigation',
      title: item.label,
      subtitle: `${group.label} · ${item.path}`,
      keywords: [item.path, group.label, item.label],
      run: () => {
        void router.push(item.path)
      },
    })),
  )
  return [
    ...navCommands,
    {
      id: 'theme:light',
      group: 'theme',
      title: t('切换到浅色主题（Light）'),
      subtitle: t('白昼默认清透模式'),
      keywords: ['light', 'theme', '浅色', '主题'],
      run: () => setThemePreference('light'),
    },
    {
      id: 'theme:dark',
      group: 'theme',
      title: t('切换到深色主题（Dark）'),
      subtitle: t('深海蓝黑夜航模式'),
      keywords: ['dark', 'theme', '深色', '夜间', '主题'],
      run: () => setThemePreference('dark'),
    },
    {
      id: 'theme:system',
      group: 'theme',
      title: t('主题跟随系统'),
      subtitle: 'prefers-color-scheme',
      keywords: ['system', 'auto', '跟随系统'],
      run: () => setThemePreference('system'),
    },
    {
      id: 'action:locale',
      group: 'actions',
      title: t('切换界面语言（中 / EN）'),
      keywords: ['language', 'locale', 'zh', 'en', '语言'],
      run: () => toggleLocale(),
    },
    {
      id: 'action:refresh',
      group: 'actions',
      title: t('刷新全部控制台数据'),
      keywords: ['refresh', 'reload', '刷新'],
      run: () => handleGlobalRefresh(),
    },
  ]
})

function isActive(path: string): boolean {
  return path === '/' ? route.path === '/' : route.path.startsWith(path)
}

async function handleGlobalRefresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  sidebarOpen.value = false
  signalRefresh()
  const result = await refreshLayoutStatus()
  const issue = result.infoError ?? result.healthError
  if (issue) {
    reportError(issue, { toast: false })
    pushToast(t('刷新未完全成功，请查看诊断信息'), 'error')
  } else {
    pushToast(t('控制台数据已刷新'), 'success')
  }
  refreshing.value = false
}

async function refreshLayoutStatus() {
  if (onDiagnosticsRoute.value) {
    return { infoError: null, healthError: await refreshHealthOnly() }
  }
  return refreshSystem()
}

function closeOverlays(): void {
  sidebarOpen.value = false
  scopePopoverOpen.value = false
  authPopoverOpen.value = false
}

function toggleScopePopover(): void {
  authPopoverOpen.value = false
  scopePopoverOpen.value = !scopePopoverOpen.value
}

function toggleAuthPopover(): void {
  scopePopoverOpen.value = false
  tokenDraft.value = bearerToken()
  authPopoverOpen.value = !authPopoverOpen.value
}

function handleOutsideClick(event: MouseEvent): void {
  const target = event.target as HTMLElement | null
  if (!target?.closest('.popover-anchor')) {
    scopePopoverOpen.value = false
    authPopoverOpen.value = false
  }
}

watch(
  () => route.fullPath,
  () => {
    closeOverlays()
  },
)

watch(sidebarOpen, async (open) => {
  await nextTick()
  if (open) {
    sidebar.value?.querySelector<HTMLAnchorElement>('.nav-link')?.focus()
  } else {
    menuButton.value?.focus()
  }
})

onMounted(() => {
  window.addEventListener('click', handleOutsideClick)
  void refreshLayoutStatus()
})

onBeforeUnmount(() => {
  window.removeEventListener('click', handleOutsideClick)
})
</script>

<template>
  <div class="layout" :class="{ 'layout--collapsed': sidebarCollapsed }" @keydown.esc="closeOverlays">
    <header class="topbar">
      <div class="topbar__identity">
        <button
          ref="menuButton"
          type="button"
          class="icon-button topbar__menu"
          :aria-label="t('打开导航')"
          :aria-expanded="sidebarOpen"
          aria-controls="primary-navigation"
          @click="sidebarOpen = !sidebarOpen"
        >
          <AppIcon :name="sidebarOpen ? 'close' : 'menu'" size="18" />
        </button>

        <button
          type="button"
          class="icon-button topbar__collapse"
          :aria-label="sidebarCollapsed ? t('展开侧栏') : t('折叠侧栏')"
          :title="sidebarCollapsed ? t('展开侧栏') : t('折叠侧栏')"
          @click="toggleSidebarCollapsed"
        >
          <AppIcon :name="sidebarCollapsed ? 'chevron-right' : 'chevron-left'" size="16" />
        </button>

        <RouterLink to="/" class="brand" :aria-label="t('QualityOS 管理台首页')">
          <svg class="brand__mark" viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <path
              class="brand__shield-fill"
              d="M12 2.4L19.8 5.9V12.1C19.8 16.9 16.5 20.6 12 22C7.5 20.6 4.2 16.9 4.2 12.1V5.9L12 2.4Z"
            />
            <path
              class="brand__shield-check"
              d="M8.6 12.2L11 14.6L15.7 9.7"
            />
          </svg>
          <span class="brand__name">QualityOS</span>
          <span class="brand__slash" aria-hidden="true">/</span>
          <span class="brand__product">Agent</span>
        </RouterLink>

        <nav class="topbar__breadcrumb" :aria-label="t('当前位置')">
          <span class="topbar__crumb-group">{{ currentGroupTitle }}</span>
          <span class="topbar__crumb-sep" aria-hidden="true">/</span>
          <span class="topbar__crumb-current">{{ currentTitle }}</span>
        </nav>
      </div>

      <button
        type="button"
        class="cmd-trigger"
        :aria-label="t('打开快速命令面板')"
        @click="openCommandPalette"
      >
        <AppIcon name="search" size="14" />
        <span class="cmd-trigger__text">{{ t('搜索页面或命令...') }}</span>
        <kbd class="cmd-trigger__kbd mono">⌘K</kbd>
      </button>

      <div class="topbar__actions">
        <div class="popover-anchor">
          <button
            type="button"
            class="scope-pill"
            :aria-expanded="scopePopoverOpen"
            :aria-label="t('切换项目与环境作用域')"
            @click.stop="toggleScopePopover"
          >
            <span class="mono">{{ activeProject }} / {{ activeEnv }}</span>
            <AppIcon name="chevron-down" size="12" />
          </button>

          <div v-if="scopePopoverOpen" class="popover-panel" role="dialog" :aria-label="t('项目与环境作用域')">
            <div class="popover-panel__title">{{ t('项目与环境作用域') }}</div>
            <div class="popover-panel__fields">
              <label class="form-field">
                <span class="form-label">{{ t('项目 (projectId)') }}</span>
                <input
                  v-model="projectDraft"
                  class="input mono"
                  type="text"
                  autocomplete="off"
                  placeholder="default"
                  @keydown.enter="applyProjectScope"
                />
              </label>
              <label class="form-field">
                <span class="form-label">{{ t('环境 (env)') }}</span>
                <input
                  v-model="envDraft"
                  class="input mono"
                  type="text"
                  autocomplete="off"
                  placeholder="local"
                  @keydown.enter="applyProjectScope"
                />
              </label>
            </div>
            <div v-if="recentScopes.length > 0" class="popover-panel__recent">
              <span class="field-help">{{ t('最近使用') }}</span>
              <div class="button-row">
                <button
                  v-for="entry in recentScopes"
                  :key="`${entry.projectId}:${entry.env}`"
                  type="button"
                  class="btn btn--ghost btn--sm mono"
                  @click="pickRecentScope(entry)"
                >
                  {{ entry.projectId }} / {{ entry.env }}
                </button>
              </div>
            </div>
            <div class="popover-panel__footer">
              <button type="button" class="btn btn--secondary btn--sm" @click="scopePopoverOpen = false">
                {{ t('取消') }}
              </button>
              <button type="button" class="btn btn--primary btn--sm" @click="applyProjectScope">
                {{ t('应用切换') }}
              </button>
            </div>
          </div>
        </div>

        <div class="popover-anchor">
          <button
            type="button"
            class="auth-pill"
            :class="`auth-pill--${authStatusTone}`"
            :aria-expanded="authPopoverOpen"
            :aria-label="t('配置访问令牌')"
            @click.stop="toggleAuthPopover"
          >
            <AppIcon name="shield" size="13" />
            <span class="auth-pill__label">{{ authStatusLabel }}</span>
          </button>

          <div v-if="authPopoverOpen" class="popover-panel" role="dialog" :aria-label="t('访问令牌配置')">
            <div class="popover-panel__title">{{ t('Bearer 访问令牌') }}</div>
            <label class="form-field">
              <span class="form-label">{{ t('访问令牌') }}</span>
              <div class="token-input-row">
                <input
                  v-model="tokenDraft"
                  class="input mono"
                  :type="showTokenPlain ? 'text' : 'password'"
                  autocomplete="off"
                  :placeholder="t('粘贴 Bearer 令牌')"
                  @keydown.enter="saveBearerToken"
                />
                <button
                  type="button"
                  class="icon-button"
                  :aria-label="showTokenPlain ? t('隐藏令牌') : t('显示令牌')"
                  @click="showTokenPlain = !showTokenPlain"
                >
                  <AppIcon name="eye" size="15" />
                </button>
              </div>
              <span class="field-help">{{ t('仅保存在当前浏览器 localStorage，不上传第三方。') }}</span>
            </label>
            <div class="popover-panel__footer">
              <button type="button" class="btn btn--ghost btn--sm" @click="clearBearerToken">
                {{ t('清空') }}
              </button>
              <button type="button" class="btn btn--primary btn--sm" @click="saveBearerToken">
                {{ t('保存令牌') }}
              </button>
            </div>
          </div>
        </div>

        <UiThemeToggle />

        <button
          type="button"
          class="locale-toggle"
          :aria-label="switchTitle"
          :title="switchTitle"
          :data-locale="locale"
          @click="toggleLocale"
        >
          <AppIcon name="language" size="14" />
          <span>{{ switchLabel }}</span>
        </button>

        <span class="health" :class="`health--${healthState}`" :title="healthLabel">
          <span class="status-dot" aria-hidden="true" />
          <span class="health__label">{{ healthLabel }}</span>
        </span>

        <button
          type="button"
          class="icon-button topbar__refresh"
          :disabled="refreshing"
          :aria-label="lastRefreshTitle"
          :title="lastRefreshTitle"
          @click="handleGlobalRefresh"
        >
          <AppIcon name="refresh" size="15" :class="{ spinning: refreshing }" />
        </button>
      </div>
    </header>

    <div class="shell">
      <div
        v-if="sidebarOpen"
        class="sidebar-scrim"
        aria-hidden="true"
        @click="sidebarOpen = false"
      />

      <aside
        id="primary-navigation"
        ref="sidebar"
        class="sidebar"
        :class="{ 'sidebar--open': sidebarOpen, 'sidebar--collapsed': sidebarCollapsed }"
        :aria-label="t('主导航')"
      >
        <div class="sidebar__inner">
          <div v-for="group in navGroups" :key="group.id" class="sidebar__group">
            <div v-if="!sidebarCollapsed" class="sidebar__group-label">
              {{ group.label }}
            </div>
            <nav class="sidebar__nav">
              <RouterLink
                v-for="item in group.items"
                :key="item.path"
                :to="item.path"
                class="nav-link"
                :class="{ 'is-active': isActive(item.path) }"
                :title="sidebarCollapsed ? item.label : undefined"
                :aria-current="isActive(item.path) ? 'page' : undefined"
              >
                <AppIcon :name="item.icon" size="17" />
                <span v-if="!sidebarCollapsed" class="nav-link__label">{{ item.label }}</span>
              </RouterLink>
            </nav>
          </div>
        </div>

        <div class="sidebar__footer">
          <span class="status-dot sidebar__footer-dot" aria-hidden="true" />
          <div v-if="!sidebarCollapsed" class="sidebar__footer-copy">
            <span class="sidebar__footer-title">QualityOS · Agent Runtime</span>
            <span class="sidebar__footer-version mono">{{ versionText }}</span>
          </div>
        </div>
      </aside>

      <main class="main">
        <slot />
      </main>
    </div>

    <UiCommandPalette :commands="paletteCommands" />
    <ToastStack />
    <DiagnosticDrawer />
  </div>
</template>

<style scoped>
.layout {
  min-height: 100vh;
  background: var(--qos-bg-canvas);
}

.topbar {
  position: fixed;
  z-index: var(--z-topbar);
  top: 0;
  right: 0;
  left: 0;
  display: flex;
  height: var(--topbar-height);
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 0 var(--space-4);
  border-bottom: 1px solid var(--qos-border-default);
  background: var(--qos-bg-chrome);
}

.topbar__identity,
.topbar__actions {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: var(--space-2);
}

.topbar__menu {
  display: none;
}

.brand {
  display: inline-flex;
  align-items: center;
  flex: 0 0 auto;
  gap: 6px;
  color: var(--qos-text-primary);
  text-decoration: none;
}

.brand:hover {
  color: var(--qos-text-primary);
}

.brand__mark {
  display: block;
  width: 22px;
  height: 22px;
  flex: none;
}

.brand__shield-fill {
  fill: var(--qos-brand-soft);
  stroke: var(--qos-brand);
  stroke-width: 1.8;
  stroke-linejoin: round;
}

.brand__shield-check {
  fill: none;
  stroke: var(--qos-brand);
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.brand__name {
  font-size: var(--fs-14);
  font-weight: 600;
  letter-spacing: -0.01em;
}

.brand__slash {
  color: var(--qos-border-strong);
  font-size: var(--fs-13);
}

.brand__product {
  color: var(--qos-text-secondary);
  font-size: var(--fs-13);
  font-weight: 500;
}

.topbar__breadcrumb {
  display: inline-flex;
  min-width: 0;
  align-items: center;
  gap: 6px;
  padding-left: var(--space-3);
  border-left: 1px solid var(--qos-border-default);
  font-size: var(--fs-12);
  white-space: nowrap;
}

.topbar__crumb-group,
.topbar__crumb-sep {
  color: var(--qos-text-muted);
}

.topbar__crumb-current {
  color: var(--qos-text-primary);
  font-weight: 500;
}

.cmd-trigger {
  display: inline-flex;
  height: 32px;
  min-width: 210px;
  max-width: 280px;
  flex: 0 1 240px;
  align-items: center;
  gap: var(--space-2);
  padding: 0 10px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-2);
  color: var(--qos-text-muted);
  cursor: pointer;
  font-size: var(--fs-12);
  transition:
    border-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.cmd-trigger:hover {
  border-color: var(--qos-border-strong);
  color: var(--qos-text-primary);
}

.cmd-trigger__text {
  flex: 1 1 auto;
  overflow: hidden;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cmd-trigger__kbd {
  padding: 1px 5px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-xs);
  background: var(--qos-surface-1);
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.popover-anchor {
  position: relative;
}

.scope-pill,
.auth-pill {
  display: inline-flex;
  height: 30px;
  align-items: center;
  gap: 6px;
  padding: 0 10px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-pill);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  cursor: pointer;
  font-size: var(--fs-12);
  font-weight: 500;
  white-space: nowrap;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out);
}

.scope-pill:hover,
.auth-pill:hover {
  border-color: var(--qos-border-strong);
  background: var(--qos-surface-hover);
  color: var(--qos-text-primary);
}

.auth-pill--ok {
  border-color: var(--qos-signal-pass-border);
  background: var(--qos-signal-pass-soft);
  color: var(--qos-signal-pass);
}

.auth-pill--warn {
  border-color: var(--qos-signal-warn-border);
  background: var(--qos-signal-warn-soft);
  color: var(--qos-signal-warn);
}

.popover-panel {
  position: absolute;
  z-index: var(--z-palette);
  top: calc(100% + 8px);
  right: 0;
  display: flex;
  width: min(320px, calc(100vw - 24px));
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-lg);
  background: var(--qos-surface-1);
  box-shadow: var(--qos-shadow-popover);
}

.popover-panel__title {
  color: var(--qos-text-primary);
  font-size: var(--fs-13);
  font-weight: 600;
}

.popover-panel__fields {
  display: grid;
  gap: var(--space-3);
}

.popover-panel__recent {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding-top: var(--space-2);
  border-top: 1px solid var(--qos-border-subtle);
}

.popover-panel__footer {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-2);
}

.token-input-row {
  display: flex;
  align-items: center;
  gap: var(--space-1);
}

.locale-toggle {
  display: inline-flex;
  height: 32px;
  align-items: center;
  gap: 5px;
  padding: 0 8px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-sm);
  background: var(--qos-surface-1);
  color: var(--qos-text-secondary);
  cursor: pointer;
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  white-space: nowrap;
}

.locale-toggle:hover {
  border-color: var(--qos-border-strong);
  background: var(--qos-surface-hover);
  color: var(--qos-text-primary);
}

.health {
  display: inline-flex;
  height: 28px;
  align-items: center;
  gap: 6px;
  padding: 0 9px;
  border: 1px solid var(--qos-border-default);
  border-radius: var(--qos-radius-pill);
  background: var(--qos-surface-2);
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  font-weight: 500;
  white-space: nowrap;
}

.health--ok {
  border-color: var(--qos-signal-pass-border);
  background: var(--qos-signal-pass-soft);
  color: var(--qos-signal-pass);
}

.health--down {
  border-color: var(--qos-signal-fail-border);
  background: var(--qos-signal-fail-soft);
  color: var(--qos-signal-fail);
}

.health--checking {
  border-color: var(--qos-signal-warn-border);
  background: var(--qos-signal-warn-soft);
  color: var(--qos-signal-warn);
}

.topbar__refresh {
  border: 1px solid var(--qos-border-default);
  background: var(--qos-surface-1);
}

.shell {
  display: flex;
  min-height: 100vh;
  padding-top: var(--topbar-height);
}

.sidebar {
  position: fixed;
  z-index: var(--z-sidebar);
  top: var(--topbar-height);
  bottom: 0;
  left: 0;
  display: flex;
  width: var(--nav-width);
  flex-direction: column;
  justify-content: space-between;
  border-right: 1px solid var(--qos-border-default);
  background: var(--qos-bg-chrome);
  transition: width var(--duration-base) var(--ease-out);
}

.sidebar--collapsed {
  width: var(--nav-width-compact);
}

.sidebar__inner {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: var(--space-3);
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.sidebar__group {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.sidebar__group-label {
  padding: 2px 10px 4px;
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
  font-weight: 500;
}

.sidebar__nav {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.nav-link {
  display: flex;
  height: 36px;
  align-items: center;
  gap: 10px;
  padding: 0 10px;
  border-radius: var(--qos-radius-sm);
  color: var(--qos-text-secondary);
  font-size: var(--fs-13);
  font-weight: 500;
  text-decoration: none;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.sidebar--collapsed .nav-link {
  justify-content: center;
  padding: 0;
}

.nav-link:hover {
  background: var(--qos-surface-hover);
  color: var(--qos-text-primary);
}

.nav-link.is-active {
  background: var(--qos-brand-soft);
  color: var(--qos-brand);
  font-weight: 600;
}

.nav-link__label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sidebar__footer {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--qos-border-subtle);
}

.sidebar--collapsed .sidebar__footer {
  justify-content: center;
  padding: var(--space-3) 0;
}

.sidebar__footer-dot {
  color: var(--qos-signal-pass);
}

.sidebar__footer-copy {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 1px;
}

.sidebar__footer-title {
  color: var(--qos-text-secondary);
  font-size: var(--fs-12);
  font-weight: 500;
  white-space: nowrap;
}

.sidebar__footer-version {
  color: var(--qos-text-muted);
  font-size: var(--fs-12);
}

.main {
  flex: 1 1 auto;
  min-width: 0;
  margin-left: var(--nav-width);
  transition: margin-left var(--duration-base) var(--ease-out);
}

.layout--collapsed .main {
  margin-left: var(--nav-width-compact);
}

.sidebar-scrim {
  display: none;
}

@media (max-width: 1199px) {
  .topbar__breadcrumb,
  .cmd-trigger {
    display: none;
  }
}

@media (max-width: 899px) {
  .topbar__menu {
    display: inline-flex;
  }

  .topbar__collapse,
  .health__label,
  .auth-pill__label {
    display: none;
  }

  .sidebar {
    width: var(--nav-width);
    transform: translateX(-100%);
    transition: transform var(--duration-drawer) var(--ease-out);
  }

  .sidebar.sidebar--open {
    transform: translateX(0);
    box-shadow: var(--qos-shadow-popover);
  }

  .sidebar-scrim {
    position: fixed;
    z-index: calc(var(--z-sidebar) - 1);
    inset: var(--topbar-height) 0 0 0;
    display: block;
    background: var(--qos-scrim);
  }

  .main,
  .layout--collapsed .main {
    margin-left: 0;
  }
}
</style>
