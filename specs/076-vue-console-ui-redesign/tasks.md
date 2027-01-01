# Tasks: Vue 3 管理台视觉与交互设计系统重构（Q11）

**Input**: `specs/076-vue-console-ui-redesign/` & `DESIGN.md`  
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/design-system-token-contract.md`  
**Scope Reminder**: 仅重构 `/admin/` 测开控制台（Light 默认 + Dark 深海夜航双主题），不开发对外营销官网首页。

---

## Phase 1: Design Token Architecture & FOUC-Free Brand Foundation（US1 核心）

- [ ] T001 [P] Create `primitives.css` defining 4px spacing scale, typography scale (min 12px), corner radius scale (`4/6/8/12/999px`), motion timing (`150ms cubic-bezier(0.16, 1, 0.3, 1)`), and z-index scale in `qualityos-web/src/main/frontend/src/styles/tokens/primitives.css`
- [ ] T002 [P] Create `semantic-light.css` implementing full `DESIGN.md §2` Light tokens (`#F7F9FC` canvas, `#FFFFFF` chrome/surface-1, `#0A2540` text-primary, `#635BFF` brand, and WCAG AA ≥ 4.5:1 verified signal foreground/soft pairs) in `qualityos-web/src/main/frontend/src/styles/tokens/semantic-light.css`
- [ ] T003 [P] Create `semantic-dark.css` implementing full `DESIGN.md §2` Dark Deep-Navy tokens (`#0E131F` canvas, `#131A29` chrome, `#172033` surface-1, `#1E2940` surface-2, `#7A73FF` brand, subtle top highlight, zero `#000000`) in `qualityos-web/src/main/frontend/src/styles/tokens/semantic-dark.css`
- [ ] T004 [P] Replace `public/favicon.svg` with the QualityOS Geometric Verification Shield SVG (`DESIGN.md §3`) and update `index.html` with FOUC-free inline theme script (`localStorage('qualityos.theme')`, default `'light'`), `#F7F9FC` theme-color, and clean QualityOS title in `qualityos-web/src/main/frontend/public/favicon.svg` and `qualityos-web/src/main/frontend/index.html`
- [ ] T005 [P] Create `useTheme.ts` composable supporting `'light' | 'dark' | 'system'`, `matchMedia` listener, `data-theme` & `<meta name="theme-color">` sync in `qualityos-web/src/main/frontend/src/composables/useTheme.ts`
- [ ] T006 Refactor `tokens.css`, `base.css`, `layout.css`, `actions.css`, `forms.css`, `chips.css`, `alerts.css`, `dialog.css`, `states.css`, and `motion.css` to import `tokens/*.css`, remove every hardcoded hex/rgb/rgba color, enable `.tabular` (`font-variant-numeric: tabular-nums`), and enforce `@media (prefers-reduced-motion: reduce)` in `qualityos-web/src/main/frontend/src/styles/`

---

## Phase 2: Shared Atomic Components & Unified SVG Icon Set

- [ ] T007 [P] Upgrade `AppIcon.vue` to a complete, consistent 24×24 1.6px-stroke linear SVG icon set with distinct icons for all 15+ navigation items, theme toggle, shield auth, command search, drawer close, and status badges (zero emojis) in `qualityos-web/src/main/frontend/src/components/AppIcon.vue`
- [ ] T008 [P] Create `UiButton.vue` (`primary`/`secondary`/`ghost`/`danger` × `sm`/`md`, built-in loading spinner & disabled lock) and `UiSegmented.vue` in `qualityos-web/src/main/frontend/src/components/UiButton.vue` and `qualityos-web/src/main/frontend/src/components/UiSegmented.vue`
- [ ] T009 [P] Create `UiDrawer.vue` and `UiModal.vue` with accessible `role="dialog"`, `Esc` close, backdrop scrim, focus management, and 220ms enter / 140ms exit motion in `qualityos-web/src/main/frontend/src/components/UiDrawer.vue` and `qualityos-web/src/main/frontend/src/components/UiModal.vue`
- [ ] T010 [P] Create `UiCodeBlock.vue` (monospace JSON/YAML display, schema/language header bar, copy button) and `UiThemeToggle.vue` (`light`/`dark`/`system` selector) in `qualityos-web/src/main/frontend/src/components/UiCodeBlock.vue` and `qualityos-web/src/main/frontend/src/components/UiThemeToggle.vue`
- [ ] T011 [P] Upgrade `StatusChip.vue` to enforce semantic icon/dot + text (never color-only) using `--qos-signal-*` tokens in `qualityos-web/src/main/frontend/src/components/StatusChip.vue`

---

## Phase 3: User Story 2 - 56px Topbar, 4-Group Collapsible Sidebar & `⌘K` Command Palette（Priority: P1）

**Goal**: 彻底治理顶栏裸输入框拥挤与侧栏 16 项无分组问题，并交付键盘驱动的 `⌘K` 全局命令面板。  
**Independent Test**: 顶栏无裸原生输入框，上下文胶囊与鉴权盾牌 Popover 可用；侧栏 4 分组可折叠；`⌘K`/`Ctrl+K` 键盘搜索跳转与 `Esc` 正常；零旧 `sable-forge`/`CORE STAGE` 残留。

- [ ] T012 [P] [US2] Create `useCommandPalette.ts` and `UiCommandPalette.vue` supporting global `⌘K`/`Ctrl+K` hotkey, fuzzy filtering across all routes + theme/locale/refresh actions, `ArrowUp`/`ArrowDown`/`Enter`/`Esc` keyboard navigation in `qualityos-web/src/main/frontend/src/composables/useCommandPalette.ts` and `qualityos-web/src/main/frontend/src/components/UiCommandPalette.vue`
- [ ] T013 [US2] Refactor `AdminLayout.vue` to 56px topbar (QualityOS Shield Logo + product subtitle, breadcrumb, `⌘K` trigger bar, `project / env` context pill Popover with recent scopes, auth shield Popover reflecting 401/configured state, `UiThemeToggle`, locale toggle, health indicator) and 4-group collapsible sidebar (`236px` / `64px` persisted in `localStorage`), removing all `sable-forge` / `SableOS` / `CORE STAGE` legacy markup and hardcoded hex values in `qualityos-web/src/main/frontend/src/components/AdminLayout.vue`

---

## Phase 4: User Story 3 - 6 大核心页面与全站零裸色值视觉重构（Priority: P2）

**Goal**: 让总览、工作流、评测中心、会话、知识库、审计与工具 6 大高频页面达到 `DESIGN.md` 标杆水准，同时清扫其余页面全部裸色值。  
**Independent Test**: 亮/暗双主题下 6 大页面排版呼吸感清晰、数字列 `tabular-nums` 对齐、四档视口（1440/1280/768/390）零横向滚动条。

- [ ] T014 [P] [US3] Redesign `OverviewPage.vue` into Stripe-inspired light-shadow Bento Grid (4 clean KPI cards without `01 / INSTANCE` mechanical numbering, Provider connectivity matrix with latency bar, QA quick-action cards, and recent workflow/eval status summary) in `qualityos-web/src/main/frontend/src/pages/OverviewPage.vue`
- [ ] T015 [P] [US3] Redesign `WorkflowsPage.vue` with compact definition cards, Master-Detail split, horizontal visual Pipeline Stepper (`TOOL` blue / `AI` violet / `GATE` amber), Warp-style execution trace blocks, and `UiCodeBlock` node output inspection in `qualityos-web/src/main/frontend/src/pages/WorkflowsPage.vue`
- [ ] T016 [P] [US3] Redesign `EvalPage.vue` with Gate Verdict Hero Banner (3px semantic left bar + readable block reason chips), 4 baseline-delta KPI cards (`tabular-nums`), expandable per-case assertion table, and LLM judge criteria progress bar drawer in `qualityos-web/src/main/frontend/src/pages/EvalPage.vue`
- [ ] T017 [P] [US3] Redesign `SessionsPage.vue` into a 3-pane collapsible workspace (760px max reading measure, `UiCodeBlock` for code/JSON, multimodal image grid + lightbox, floating rounded composer with image/schema/async controls, collapsible run progress drawer) in `qualityos-web/src/main/frontend/src/pages/SessionsPage.vue`
- [ ] T018 [P] [US3] Redesign `KnowledgePage.vue` with `UiSegmented` QA/Generic switcher, unified filter toolbar, `QaDocType` semantic chips, and search hit cards with relevance score bars in `qualityos-web/src/main/frontend/src/pages/KnowledgePage.vue`
- [ ] T019 [P] [US3] Redesign `AuditPage.vue`, `ToolsPage.vue`, and `OperationsPage.vue` with sticky headers, 44px dense rows, right-aligned `tabular-nums` latency/tokens, and `UiDrawer` for long JSON payloads/errors in `qualityos-web/src/main/frontend/src/pages/AuditPage.vue`, `qualityos-web/src/main/frontend/src/pages/ToolsPage.vue`, and `qualityos-web/src/main/frontend/src/pages/OperationsPage.vue`
- [ ] T020 [US3] Sweep all remaining pages and components (`AgentsPage.vue`, `AgentDetailPage.vue`, `AgentDiagnosticsPage.vue`, `PersonasPage.vue`, `MemoryPage.vue`, `SandboxWhitelistPage.vue`, `HooksPage.vue`, `SchedulesPage.vue`, `NotifyChannelsPage.vue`, `DiagnosticDrawer.vue`, `InteractionDrawer.vue`, `RunProgressPanel.vue`, `SessionTodoPanel.vue`, `PageHeader.vue`, `ToastStack.vue`) to remove 100% of hardcoded colors and align spacing/borders/radii to `--qos-*` tokens in `qualityos-web/src/main/frontend/src/`

---

## Phase 5: Automated Design Gates, Static Build & Verification（TC-Q11-01 ~ TC-Q11-08）

- [ ] T021 [P] Create `design-system-gates.test.mjs` enforcing: (1) zero raw hex/rgb/rgba outside `src/styles/tokens/`, (2) WCAG 2.1 AA contrast ≥ 4.5:1 on both Light & Dark semantic token pairs, (3) zero legacy `sable-forge`/`SableOS`/`CORE STAGE` strings, (4) zero external CDN `<link>`/`<script>`/`@import`/`url(http...)` in `index.html` and built `static/admin/**`, and (5) `useTheme` / `useCommandPalette` unit tests in `qualityos-web/src/main/frontend/scripts/design-system-gates.test.mjs`
- [ ] T022 Run `npm ci && npm run test && npm run build` in `qualityos-web/src/main/frontend/` and verify static bundle updates in `qualityos-web/src/main/resources/static/admin/**`
- [ ] T023 Run `mvn -B clean verify` and `py -3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar`, verifying 14 modules green and 0 regressions
- [ ] T024 Perform 4-viewport (`1440`/`1280`/`768`/`390`) & Light/Dark visual verification on the running Fat JAR, capture before/after or Light/Dark screenshot evidence, write `specs/076-vue-console-ui-redesign/acceptance-report.md`, and mark Q11 checked in `docs/requirements/qualityos/README.md`

---

## Dependencies & Execution Order

- **Phase 1 (T001–T006)** blocks Phase 2–4; T001–T005 can run in parallel before T006.
- **Phase 2 (T007–T011)** can run fully in parallel after Phase 1.
- **Phase 3 (T012–T013)** completes the global shell; **Phase 4 (T014–T020)** page redesigns can run in parallel (T016 depends on Q10 creating `EvalPage.vue`).
- **Suggested Execution Order across Q10 & Q11**: Option A — finish `075` (Q10) first so all pages exist, then execute `076` (Q11) cleanly across all 17 pages; Option B — run `076` Phase 1–3 (Tokens + Shell) first so Q10 builds directly on `--qos-*` tokens.
