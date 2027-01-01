# QualityOS Design System (`DESIGN.md`)

> **OpenDesign Standard · Single Source of Truth for All QualityOS Products & AI Coding Agents**
>
> **定稿风格**：**配方 2 ·「浅色大厂流体高级派（Stripe + Linear + Warp）」**——官网/首页具备 Stripe 级流体极光视觉冲击力与悬浮产品窗，控制台与中台具备 Linear Light + Stripe Dashboard 级清透耐看体验，同时原生内置深海蓝黑 Dark 夜间模式。
>
> **适用范围**：QualityOS 全栈测开生态的全部前端界面——`qualityos-agent`（Vue 3 调试控制台）、`qualityos-hub`（用例与质量中台）、`qualityos-precision`（精准测试与覆盖率）、`qualityos-perf`（压测）、`qualityos-chaos`（混沌演练）、`qualityos-eval-platform`（AI 评测与红队）以及 `qualityos-docs`（独立官网与文档站）。
>
> 任何 AI Coding Agent（Claude Code / Codex / Cursor / Antigravity）在 QualityOS 任意子仓编写或修改 UI 时，**必须先读取本文件并严格遵循其中全部 Token、排版、组件与禁止项规则**。

---

## 1. Visual Theme & Atmosphere（视觉气质与设计哲学）

- **核心意象**：**Luminous Precision Infrastructure（清透流体 · 精密质量基础设施）**
- **标杆基因融合**：
  - **Stripe（75%）**：清透蓝灰白画布（`#F7F9FC`）、纯白轻阴影浮层卡片、深海蓝正文（`#0A2540`）、优雅品牌靛蓝（`#635BFF`）；官网与首页使用标志性的柔和多色流体极光渐变与悬浮真实交互窗。
  - **Linear（20%）**：56px 极简顶栏、`⌘K` 全局命令面板、4 分组可折叠侧栏、1px 柔和发丝边框与高密度清爽表格骨架。
  - **Warp（5%）**：会话调试、工具调用与审计轨迹采用“块状独立信息卡片”，清晰区分每一步确定性工具与 AI 推理。
- **一脉双态原则（Two Expressions, One DNA）**：
  1. **Focus 控制台耐看态（本次 Q10/Q11 唯一开发范围，覆盖 `qualityos-agent` `/admin/` 及后续 `qualityos-hub` 等全部业务后台）**：关闭任何花哨背景装饰，回归极致干净的 `#F7F9FC` 画布 + `#FFFFFF` 卡片（与深海蓝黑夜间模式），把视觉重心 100% 让给用例文本、代码 Diff、工作流节点与红绿门禁信号，盯 8 小时零眼疲劳。
  2. **Showcase 高端官网炫技态（本次不开发！留待 Phase 5 独立 `qualityos-docs` 官网仓专项攻坚）**：未来的独立官网与产品着陆页必须追求 **Awwwards / 顶级开源旗舰水准**（绝不能用静态普通卡片应付），必须在保留本文件品牌色与字体基因的前提下，引入 WebGL/Shader 动态流体、3D 几何/拓扑交互、丝滑滚动叙事（Smooth Scroll）与实时产品微演示；具体必读参考网站详见 **§10**。

---

## 2. Color Palette & Semantic Roles（完整双主题色彩 Token）

> 严格采用三层架构：`Primitive（基础色板）→ Semantic（语义角色）→ Component（组件消费）`。所有文字与背景组合强制满足 **WCAG 2.1 AA（正文 ≥ 4.5:1，大标题/非文本 ≥ 3:1）**。

### 2.1 Surface & Border（表面与边界层次）

| 语义 Token | 浅色 Light（默认主模式） | 深色 Dark（深海夜航模式） | 使用角色 |
| --- | --- | --- | --- |
| `--qos-bg-canvas` | `#F7F9FC` | `#0E131F` | 页面最底层画布（微冷淡蓝灰 / 深海夜蓝黑） |
| `--qos-bg-chrome` | `#FFFFFF` | `#131A29` | 顶栏、左侧导航栏与壳层框架 |
| `--qos-surface-1` | `#FFFFFF` | `#172033` | 主卡片、数据表格容器、表单面板 |
| `--qos-surface-2` | `#F1F5F9` | `#1E2940` | 嵌套面板、表头、代码块底色、只读槽 |
| `--qos-surface-hover` | `#EDF2F7` | `#26334F` | 菜单项、表格行、幽灵按钮悬停态 |
| `--qos-border-subtle` | `#EDF2F7` | `#1F2B42` | 表格内部分割线、弱分隔 |
| `--qos-border-default` | `#E3E8EE` | `#273552` | 标准卡片外框、顶栏/侧栏分割线 |
| `--qos-border-strong` | `#CBD5E1` | `#384B70` | 输入框边框、次级按钮边框、悬停强调边 |

### 2.2 Typography Colors（文字层级）

| 语义 Token | 浅色 Light | 深色 Dark | 使用角色 |
| --- | --- | --- | --- |
| `--qos-text-primary` | `#0A2540` | `#F1F5F9` | 标题、正文、核心指标（Stripe 经典深海蓝黑，比纯黑更高级耐看） |
| `--qos-text-secondary` | `#425466` | `#9FB0C9` | 字段标签、表头、辅助说明 |
| `--qos-text-muted` | `#697386` | `#6F82A1` | 时间戳、次级 ID、占位符（≥ 4.5:1 达标） |
| `--qos-text-inverse` | `#FFFFFF` | `#FFFFFF` | 主按钮与深色胶囊内反白文字 |

### 2.3 Brand & Verification Signal Colors（品牌色与测开专属信号色）

| 语义 Token | 浅色 Light | 深色 Dark | Soft 浅底（Light / Dark） | 明确语义（严禁混用） |
| --- | --- | --- | --- | --- |
| `--qos-brand` | `#635BFF` | `#7A73FF` | `rgba(99,91,255,0.09)` / `rgba(122,115,255,0.18)` | 品牌主色（Stripe 理性靛蓝）：主 CTA、导航激活态、焦点环、主链接 |
| `--qos-brand-hover` | `#4F46E5` | `#938DFF` | — | 主按钮悬停态 |
| `--qos-brand-ink` | `#0A2540` | `#FFFFFF` | — | 官网/营销高对比黑蓝主按钮 |
| `--qos-signal-pass` | `#0E9F6E` | `#34D399` | `#DEF7EC` / `rgba(52,211,153,0.15)` | `PASS`、`GATE_PASSED`、`SUCCEEDED`、在线、覆盖率达标 |
| `--qos-signal-fail` | `#DF1B41` | `#FB7185` | `#FDE8E8` / `rgba(251,113,133,0.15)` | `FAIL`、`GATE_FAILED`、`DENIED`、危险操作、门禁阻断 |
| `--qos-signal-warn` | `#C27803` | `#FBBF24` | `#FDF6B2` / `rgba(251,191,36,0.15)` | `FLAKY`、`TIMED_OUT`、`CANCELLED`、降级、覆盖率告警 |
| `--qos-signal-ai` | `#7C3AED` | `#C084FC` | `#F3E8FF` / `rgba(192,132,252,0.16)` | **AI 专属紫**：`AGENT_NODE`、LLM 裁判、AI 生成草稿、自动自愈 |
| `--qos-signal-info` | `#0284C7` | `#38BDF8` | `#E0F2FE` / `rgba(56,189,248,0.15)` | `RUNNING`、确定性工具节点、精准测试覆盖高亮 |

### 2.4 Showcase Aurora Gradient（仅限官网/首页 Hero 使用）

```css
/* 仅用于 qualityos-docs 官网 Hero 与独立营销落地页；控制台页面严禁大面积铺底 */
--qos-aurora-bg:
  radial-gradient(ellipse 60% 55% at 12% 8%, rgba(99, 91, 255, 0.22), transparent 62%),
  radial-gradient(ellipse 55% 50% at 88% 12%, rgba(0, 212, 255, 0.24), transparent 60%),
  radial-gradient(ellipse 50% 45% at 62% 88%, rgba(255, 118, 178, 0.18), transparent 62%),
  radial-gradient(ellipse 45% 40% at 22% 82%, rgba(128, 233, 255, 0.20), transparent 60%),
  #F6F9FC;
```

---

## 3. Brand Mark & Visual Identity（品牌标识规范）

- **唯一品牌标志**：**QualityOS 几何质检盾徽（Geometric Verification Shield）**
  - 24×24 矢量 SVG，1.8px 描边盾形外框 + 14% 主色微填充 + 2px 圆角对勾；颜色绑定 `--qos-brand`。
  - **彻底清零旧资产**：严禁出现旧 `sable-forge` 图标、荧光橙渐变、`SableOS` 或 `CORE STAGE` 字样。
- **产品家族命名格式**：`QualityOS`（600 字重） + `/` + 子产品名（次级色 500 字重）：
  - `QualityOS / Agent`（智能体引擎控制台）
  - `QualityOS / Hub`（用例与质量中台）
  - `QualityOS / Precision`（精准覆盖率）
  - `QualityOS / Eval`（AI 评测平台）
  - `QualityOS / Docs`（官网与文档门户）

---

## 4. Typography Rules（排版与字体规范）

- **离线零外链字体栈（强制内网秒开）**：
  - UI 正文：`Inter, "SF Pro Text", "PingFang SC", "Segoe UI", "Microsoft YaHei", system-ui, sans-serif`
  - 代码 / ID / 数值：`"JetBrains Mono", "SFMono-Regular", Menlo, Consolas, monospace`
- **字号与行高阶梯（最小正文 ≥ 12px）**：
  - `Hero Display / 官网主标`：`40px–48px / 1.1`，字重 `700`，字距 `-0.03em`
  - `Page Title / 控制台页头`：`20px / 28px`，字重 `600`，字距 `-0.015em`
  - `Section Title / 卡片标题`：`15px–16px / 22px`，字重 `600`
  - `Body / 正文与对话`：`14px / 22px`，字重 `400`（长文最大行宽 `760px`）
  - `Control & Table / 表单与表格`：`13px / 20px`，字重 `400–500`
  - `Meta & Badge / 元数据与表头`：`12px / 18px`，字重 `500`
  - `KPI Figure / 核心数字`：`24px–28px / 32px`，字重 `600–700`，**强制 `font-variant-numeric: tabular-nums`**
- **数字与标识符铁律**：所有 `runId`、`caseKey`、`traceId`、`sha256`、耗时、Token、通过率、覆盖率百分比强制等宽字体 + `tabular-nums`。

---

## 5. Spacing, Shape & Elevation（间距、圆角与海拔）

- **间距基准**：严格 `4px` 倍数阶梯（`4 / 8 / 12 / 16 / 20 / 24 / 32 / 48px`）。
- **圆角梯度**：
  - `--qos-radius-xs: 4px`（代码标签、节点类型小标）
  - `--qos-radius-sm: 6px`（按钮、输入框、菜单项）
  - `--qos-radius-md: 8px`（标准控制台卡片、表格外框、代码块容器）
  - `--qos-radius-lg: 12px`（弹窗、抽屉、大图灯箱、命令面板）
  - `--qos-radius-xl: 16px`（官网悬浮演示窗）
  - `--qos-radius-pill: 999px`（状态胶囊、环境胶囊、官网圆角主按钮）
- **海拔与阴影（Stripe 标志性细腻多层次投影）**：
  - Light 卡片：`0 2px 5px rgba(10, 37, 64, 0.04), 0 1px 1px rgba(10, 37, 64, 0.03)`
  - Light 悬浮弹层/抽屉：`0 14px 36px rgba(10, 37, 64, 0.12), 0 4px 10px rgba(10, 37, 64, 0.05)`
  - Light 官网主悬浮窗：`0 24px 50px rgba(10, 37, 64, 0.10), 0 4px 12px rgba(10, 37, 64, 0.05)`
  - Dark 卡片：依赖 `--qos-surface-1` 色差 + 1px `--qos-border-default` + 顶部极微弱高光 `inset 0 1px 0 rgba(255, 255, 255, 0.05)`；弹层配 `0 18px 44px rgba(0, 0, 0, 0.50)`。
- **Z-Index 层级**：Base `0` / Sticky 表头 `10` / Sidebar `30` / Topbar `40` / Drawer & Modal `50` / Command Palette `60` / Toast `70`。

---

## 6. Global Shell & Layout Principles（全栈统一壳层）

1. **控制台顶栏（`56px` 固定高）**：
   - 左：`[折叠按钮] [QualityOS 盾徽 / 子产品名] / [面包屑]`
   - 中：**`⌘K` / `Ctrl+K` 全局命令面板触发栏**（快速跳页、搜 Run/用例、切主题/语言）
   - 右：**项目/环境上下文胶囊**（`demo / fat ▾`，点击弹 Popover）+ **鉴权盾牌**（点击弹 Popover 设 Token，绝不裸露密码输入框）+ **主题三态切换（浅色/深色/跟随系统）** + **语言切换** + **健康状态灯**。
2. **左侧导航栏（`236px` 展开 / `64px` 图标折叠态）**：
   - 强制 4 大业务分组，配 1.6px 线性 SVG 图标（禁止同层图标复用）：
     - **工作台**：总览、会话调试
     - **测开流水线**：工作流、评测中心、知识库（Hub 扩展：用例库、精准覆盖率、压测、混沌）
     - **智能体与能力**：Agents、人格库、工具与 MCP、记忆
     - **治理与观测**：运行与证据、审计查询、沙箱白名单、Hook、定时、通知
3. **最大内容宽度**：常规控制面 `1440px` 居中；高密度用例表与覆盖率源码对比全宽自适应；长文本对话区 `760px` 最佳阅读行宽。

---

## 7. Component Styling Guidelines（核心组件视觉规范）

| 组件 | 规范要点 |
| --- | --- |
| **Buttons** | 控制台 `32px/36px` 高、`6px` 圆角；官网主按钮可用 `999px` 胶囊；`primary`（`--qos-brand` 靛蓝，每屏最多 1 个）、`secondary`（白/深蓝灰底 + `--qos-border-strong`）、`ghost`、`danger`（红浅底+红字，破坏性操作必配二次确认）；异步提交带禁用 + Spinner |
| **Status Badges** | `999px` 胶囊，`Soft 浅底 + 高对比语义文字 + 6px 圆点或图标`；禁止单靠颜色表达状态 |
| **Gate Hero Banner** | `--qos-surface-1` 底色 + 左侧 `3px` 语义色粗饰条（通过绿 / 阻断红）+ 基线对比摘要与操作按钮 |
| **Pipeline Stepper** | 横向连接卡片序列：`TOOL` 节点标蓝（`--qos-signal-info`）、`AI` 节点标紫（`--qos-signal-ai`）、`GATE` 节点标琥珀；点选下钻结构化 JSON |
| **Warp Execution Blocks** | 会话与运行追踪区采用独立圆角块卡片（`--qos-surface-2` + 1px 语义边框），按 `[TOOL]` / `[AGENT]` / `[GATE]` 清晰分段，绝不堆成一团无结构滚动纯文本 |
| **Data Tables** | 粘性表头（`--qos-surface-2`、`12px` 500 字重）、行高 `44px`、数值右对齐 `tabular-nums`；长 JSON 与堆栈日志收进右侧 `480px–640px` 滑出抽屉 |
| **Code & API Blocks** | 控制台代码块用 `--qos-surface-2` + 1px 边框；官网展示 API/CLI 胶囊可用深海蓝 `#0A2540` 反色块形成视觉锚点 |

---

## 8. Motion & Accessibility（动效与无障碍）

- **克制动效**：`150ms cubic-bezier(0.16, 1, 0.3, 1)`，仅动画 `opacity`、`transform`、`background-color`、`border-color`；抽屉进入 `220ms`、退出 `140ms`。
- **减弱动效尊重**：`@media (prefers-reduced-motion: reduce)` 下全局动画归零。
- **首屏防闪烁（FOUC-free）**：`index.html` 内嵌同步脚本读取 `localStorage("qualityos.theme")`，首帧前写入 `data-theme="light|dark"`（缺省 `light`）。
- **键盘与无障碍**：完整 `:focus-visible` 焦点环（`0 0 0 3px var(--qos-brand-soft)`）、纯图标按钮必配 `aria-label`、Modal/Drawer 支持 `Esc` 关闭与焦点回归。

---

## 9. Agent Guardrails（AI 编码 Do's & Don'ts）

### ✅ Do（必须做）
- 所有样式一律消费 `--qos-*` 语义 Token，先定义在 `tokens/` 再在组件使用。
- 每次新增页面或组件，**同时核验 Light（默认主模式）与 Dark（深海夜航模式）**的文字对比度与边框清晰度。
- 涉及 AI 推理/裁判/生成草稿的区域统一用 `--qos-signal-ai`（紫）标识，清晰区分确定性逻辑与 AI 能力。
- 所有数值列与 ID 强制加 `tabular-nums` 与等宽字体。

### ❌ Don't（严格禁止）
- **禁止**在任何 `.vue` / `.tsx` / 非 Token `.css` 文件中硬编码 `#xxx` / `rgb()` / `rgba()` 色值。
- **禁止**把官网的极光渐变背景大面积铺进控制台数据工作区（会干扰表格与红绿信号阅读）。
- **禁止**在深色模式使用纯黑 `#000000` 或旧版荧光橙 `#f97316`。
- **禁止**引入任何外部 CDN 字体、脚本或图片外链（必须 100% 离线内网运行）。
- **禁止**用 Emoji 充当导航或操作按钮图标；统一使用 1.6px 线性 SVG。
- **禁止**在顶栏裸露堆砌多个原生 `<input>` 输入框。

---

## 10. Benchmark Reference Directory（必读参考网站清单 · 开发前必须重新对照）

> **强制约定**：静态文档与简易预览图无法完整还原顶级网站的动效、材质与交互张力。无论是本次开发**耐看控制台**，还是未来 Phase 5 独立建设 **`qualityos-docs` 高端炫酷官网/首页**，负责执行的开发者与 AI Agent **在动手前都必须重新查阅下列对应参考网站**，按其真实水准校准成品质量。

### 10.1 未来高端炫酷首页 / 官网（`qualityos-docs`）必查参考（本次不开发，独立建仓时启用）

> **目标水准**：不做平庸静态模板页，要做具备 **WebGL / Shader / 3D 线框 / 滚动叙事 / 交互微演示** 的高记忆点顶级官网。

| 参考网站 | URL | 重点学习与复刻的高端元素 |
| --- | --- | --- |
| **Stripe** | https://stripe.com/zh-us | **浅色炫技天花板**：WebGL 动态流体极光渐变网格、斜切空间构图、多层悬浮可交互产品微窗、大厂级丝滑微动效 |
| **Factory** | https://factory.com/ | **Agent-Native 工程美学**：精密蓝图坐标网格、暗黑/高对比工业面板、实时 Agent 工作流执行演示（与 QualityOS 定位 100% 同源） |
| **Resend** | https://resend.com/ | **质感与 3D 雕塑感**：3D 金属/玻璃几何核心视觉、边缘高光折射、极度优雅的 API / SDK 交互式代码展示 |
| **Raycast** | https://www.raycast.com/ | **玻璃光影与 Bento 动效**：暗黑玻璃光泽、霓虹边缘折射、精致的悬浮模块与命令面板动效 |
| **好奇代码 (hellocode)** | https://hellocode.fun/ | **创意编程与极客星图**：WebGL/Shader 氛围地平线渐变、1px 精密线框与异形切角文件夹框、发光节点拓扑星图（极适合展示 QualityOS 14 大测开域） |
| **JIEJOE** | https://www.jiejoe.com/home | **先锋版式与丝滑交互**：Smooth Scroll 丝滑滚动、自定义加载过渡、大胆实体/描边混排大字、打破常规的趣味微交互 |
| **Awwwards** | https://www.awwwards.com/ | **前沿创意灵感库**：官网立项前按 *Dark / WebGL / Editorial / Developer Tool* 检索当年最新获奖动效趋势 |

### 10.2 控制台与业务中台（`qualityos-agent` / `qualityos-hub`）必查参考（本次 Q10/Q11 直接落地）

> **目标水准**：极度耐看、高信息密度不杂乱、键盘效率高、每天使用 8 小时不累眼。

| 参考网站 | URL | 重点学习与复刻的控制台元素 |
| --- | --- | --- |
| **Stripe Dashboard & Docs** | https://stripe.com/zh-us | 浅色中台黄金标杆：`#F7F9FC` 清透蓝灰画布、`#0A2540` 深海蓝正文、`#635BFF` 品牌靛蓝、细腻双层轻投影卡片与文档级表单排版 |
| **Linear** | https://linear.app/ | 全球控制台耐看天花板：56px 极简顶栏、`⌘K` 全局命令面板、4 分组侧边栏、1px 柔和发丝边框、零视觉噪音的高密度列表与抽屉 |
| **Warp** | https://www.warp.dev/ | 现代 AI 终端与轨迹块：将工具调用、Agent 思考、门禁断言封装为独立可折叠块卡片（直接用于 `/sessions` 与运行追踪） |
| **Supabase Studio** | https://supabase.com/ | 开发者友好型多模块控制台结构、低疲劳深色夜航层次、清晰的状态标签与 SQL/JSON 表格查阅体验 |
| **Refero** | https://refero.design/ | 真实生产级 SaaS 后台界面截图库：细化表单、表格、空态、筛选条、抽屉、对比看板等具体页面布局时对照参考 |
