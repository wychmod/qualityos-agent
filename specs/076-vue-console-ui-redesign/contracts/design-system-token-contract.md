# Design System & Token Contract（Q11）

> 本契约直接派生自根目录 `DESIGN.md`（OpenDesign 标准，配方 2：Stripe + Linear + Warp），并由 `scripts/design-system-gates.test.mjs` 自动守护。

## 1. Mandatory CSS Token Contract (`--qos-*`)

所有前端组件与样式文件必须消费以下语义变量，严禁绕过变量直接写死色值：

| Token | Light（`data-theme="light"` 默认） | Dark（`data-theme="dark"`） | 最低对比度要求 |
| --- | --- | --- | --- |
| `--qos-bg-canvas` | `#F7F9FC` | `#0E131F` | 画布底色 |
| `--qos-bg-chrome` | `#FFFFFF` | `#131A29` | 壳层底色 |
| `--qos-surface-1` | `#FFFFFF` | `#172033` | 卡片表面 |
| `--qos-surface-2` | `#F1F5F9` | `#1E2940` | 次级/表头/代码底 |
| `--qos-surface-hover` | `#EDF2F7` | `#26334F` | 悬停底 |
| `--qos-border-subtle` | `#EDF2F7` | `#1F2B42` | 弱分割线 |
| `--qos-border-default` | `#E3E8EE` | `#273552` | 常规边框 |
| `--qos-border-strong` | `#CBD5E1` | `#384B70` | 控件强调边框 |
| `--qos-text-primary` | `#0A2540` | `#F1F5F9` | vs `surface-1` ≥ 12:1 |
| `--qos-text-secondary` | `#425466` | `#9FB0C9` | vs `surface-1` ≥ 6:1 |
| `--qos-text-muted` | `#697386` | `#6F82A1` | vs `surface-1` ≥ 4.5:1 |
| `--qos-text-inverse` | `#FFFFFF` | `#FFFFFF` | vs `--qos-brand` ≥ 4.5:1 |
| `--qos-brand` | `#635BFF` | `#7A73FF` | 品牌主色 |
| `--qos-brand-hover` | `#4F46E5` | `#938DFF` | 悬停态 |
| `--qos-brand-soft` | `rgba(99, 91, 255, 0.09)` | `rgba(122, 115, 255, 0.18)` | 激活浅底 |
| `--qos-signal-pass` | `#0E9F6E` | `#34D399` | vs `pass-soft` ≥ 4.5:1（Light 必要时加深文字色 `#047857` 达标） |
| `--qos-signal-fail` | `#DF1B41` | `#FB7185` | vs `fail-soft` ≥ 4.5:1（Light 必要时加深文字色 `#B91C1C` 达标） |
| `--qos-signal-warn` | `#B45309` | `#FBBF24` | vs `warn-soft` ≥ 4.5:1 |
| `--qos-signal-ai` | `#6D28D9` | `#C084FC` | vs `ai-soft` ≥ 4.5:1 |
| `--qos-signal-info` | `#0369A1` | `#38BDF8` | vs `info-soft` ≥ 4.5:1 |

> **实现注意**：若某信号色在浅色 `Soft` 胶囊底色上经 WCAG 公式计算略低于 `4.5:1`（如 `#0E9F6E` on `#DEF7EC`），在 `semantic-light.css` 中为胶囊前景提供专用高对比文字色（如 `--qos-signal-pass-text: #047857`、`--qos-signal-fail-text: #B91C1C`），确保 `TC-Q11-03` 100% 严格通过！

## 2. Automated Gate Contracts (`scripts/design-system-gates.test.mjs`)

1. **Zero Raw Color Gate (`TC-Q11-01`)**：扫描 `src/**/*.{css,vue}`（排除 `src/styles/tokens/**`），正则检测裸写 `#([0-9a-fA-F]{3,8})\b`、`rgb\(`、`rgba\(`（仅排除 SVG 内部 `fill="none"` / `currentColor`），发现任意 1 处即失败。
2. **WCAG AA Contrast Gate (`TC-Q11-03`)**：解析 `semantic-light.css` 与 `semantic-dark.css`，按 W3C 相对亮度公式计算所有必需前景/背景对，验证比值 ≥ 4.5:1。
3. **Zero Legacy Branding Gate (`TC-Q11-04`)**：扫描 `index.html`、`public/**`、`src/**`，断言不含 `sable-forge`、`SableOS`、`CORE STAGE`。
4. **Zero External CDN Gate (`TC-Q11-08`)**：扫描构建后 `qualityos-web/src/main/resources/static/admin/**`（若已构建）及 `index.html`，断言不含 `http://` 或 `https://` 外链字体/CSS/JS 引用（允许源码注释与业务示例 URL 占位符，严格拦截 `<link>`/`<script>`/`@import`/`url(http...)`）。

## 3. Accessibility & Responsive Contract

- Breakpoints：`1440px`（宽桌面）、`1280px`（标准笔记本）、`768px`（平板，侧栏折叠/抽屉化）、`390px`（移动窄屏，零横向滚动条）。
- Keyboard：`⌘K` / `Ctrl+K` 唤醒命令面板，`Esc` 关闭任何 Popover / Drawer / Modal / Palette；全交互元素保留 `:focus-visible`。
- Motion：`@media (prefers-reduced-motion: reduce)` 强制禁用过渡与动画。
