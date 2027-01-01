# Data Model: Vue 3 管理台视觉与交互设计系统重构（Q11）

> 本特性无后端数据库与实体变更；下述为前端主题、命令面板与分组导航的 TypeScript 数据模型。

## 1. Theme State (`src/composables/useTheme.ts`)

```ts
export type ThemePreference = 'light' | 'dark' | 'system'
export type ResolvedTheme = 'light' | 'dark'
```
- Storage Key: `'qualityos.theme'`
- Default: `'light'`
- DOM Binding: `document.documentElement.dataset.theme = resolvedTheme` + `document.documentElement.style.colorScheme = resolvedTheme`
- Meta Sync: 更新 `<meta name="theme-color">`（Light `#F7F9FC` / Dark `#0E131F`）

## 2. Navigation Grouping (`src/components/AdminLayout.vue`)

```ts
export interface NavGroup {
  id: 'workspace' | 'qa-pipeline' | 'agent-capabilities' | 'governance'
  labelKey: string
  items: NavItem[]
}
```
4 组固定映射：
1. `workspace`（工作台）：`/`（总览）、`/sessions`（会话调试）
2. `qa-pipeline`（测开流水线）：`/workflows`（工作流）、`/evals`（评测中心）、`/knowledge`（知识库）
3. `agent-capabilities`（智能体与能力）：`/agents`（Agents）、`/personas`（人格库）、`/tools`（工具与 MCP）、`/memory`（记忆）
4. `governance`（治理与观测）：`/operations`（运行与证据）、`/audit`（审计查询）、`/sandbox-whitelist`（沙箱白名单）、`/hooks`（Hook 规则）、`/schedules`（定时任务）、`/notify-channels`（通知渠道）

侧边栏折叠状态：
- Storage Key: `'qualityos.sidebar.collapsed'`（`'true' | 'false'`，默认 `'false'`）

## 3. Command Palette (`src/composables/useCommandPalette.ts`)

```ts
export interface CommandItem {
  id: string
  group: 'navigation' | 'theme' | 'actions'
  title: string
  subtitle?: string
  keywords: string[]
  shortcut?: string
  run: () => void | Promise<void>
}
```

## 4. Recent Project Scopes (`AdminLayout` Context Pill Popover)
- Storage Key: `'qualityos.recent.scopes'`（JSON 数组，最多保留最近 5 条 `{ projectId, env }` 去重记录，供顶栏上下文胶囊一键切换）。
