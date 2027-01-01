# Research & Technical Decisions: Vue 3 管理台视觉与交互设计系统重构（Q11）

## Decision 1: 选定配方 2（Stripe Dashboard + Linear + Warp）作为全生态唯一设计语言
- **Decision**: 严格落地根目录 `DESIGN.md` 定义的配方 2：默认浅色主战场（`#F7F9FC` 画布 + `#FFFFFF` 轻阴影卡片 + `#0A2540` 深海蓝文字 + `#635BFF` 靛蓝主色）+ 深海夜航 Dark 模式（`#0E131F` → `#172033` + `#7A73FF`）。
- **Rationale**:
  1. 适配整个 QualityOS 全栈测开生态（不止 Agent 调试台，还覆盖未来 `qualityos-hub` 海量中文用例表格、覆盖率源码比对与质量度量 BI）；
  2. 对多 AI 模型持续协作开发容错率高，容易保持跨仓 100% 视觉一致；
  3. 原生双主题兼顾白天高可读与暗室护眼。
- **Alternatives considered**: 配方 1（翡翠蓝图暗黑派）与配方 3（极简黑白暗黑派）——评审后配方 1 淘汰，配方 3 在长中文表格和多 AI 协同维护下风险偏高，最终拍板配方 2。

## Decision 2: 控制台范围收敛，官网首页留待 Phase 5 独立建仓
- **Decision**: Q11 仅重构 `/admin/` 控制台界面，不在 `qualityos-agent` 内建设对外营销首页。
- **Rationale**: `qualityos-agent` 是单 Fat JAR 引擎，内嵌前端用于测开日常调试与运维；高动效 WebGL/3D 官网已规划至 `qualityos-docs` 独立仓库并在 `DESIGN.md §10` 锁定必查参考网站清单（Stripe / Factory / Resend / Raycast / hellocode.fun / jiejoe.com / Awwwards）。

## Decision 3: 原生 CSS Design Tokens（零重型 UI 框架）+ 自动化门禁脚本
- **Decision**: 继续使用原生 CSS Custom Properties（`--qos-*`）与轻量 Vue 3 原子组件，不引入 Element Plus / Naive UI / Tailwind 运行时；并在 `scripts/design-system-gates.test.mjs` 中编写纯 Node 自动化扫描测试守卫裸色值、WCAG AA 对比度、旧品牌残留与零外链 CDN。
- **Rationale**: 既保持内嵌静态产物极轻、离线内网 100% 秒开，又通过机器可执行门禁杜绝 AI 后续开发时偷写硬编码 `#xxx` 导致换肤失灵。

## Decision 4: FOUC-Free 首屏主题初始化
- **Decision**: 在 `index.html` `<head>` 内联 <10 行同步 `<script>`，在 Vue 挂载前读取 `localStorage.getItem('qualityos.theme')`（缺省 `'light'`，`'system'` 读 `matchMedia('(prefers-color-scheme: dark)')`）并立即设置 `document.documentElement.dataset.theme` 与 `<meta name="theme-color">`。
- **Rationale**: 消除深色模式下刷新页面时先闪白屏再变暗的视觉闪烁。
