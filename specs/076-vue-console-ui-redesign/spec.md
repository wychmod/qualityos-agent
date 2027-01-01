# Feature Specification: Vue 3 管理台视觉与交互设计系统重构（Q11）

**Feature Branch**: `076-vue-console-ui-redesign`  
**Created**: 2027-01-02  
**Status**: Draft  
**Source PRD & Design Charter**: `docs/requirements/qualityos/Q11-vue-console-ui-redesign.md` & `DESIGN.md`  
**Input**: 落地根目录 OpenDesign 设计宪章 `DESIGN.md`（配方 2：Stripe Dashboard + Linear + Warp 现代工程美学），仅针对 `/admin/` 测开调试控制台完成亮/暗双主题三层语义 Token 体系建设、旧 `SableOS` 品牌视觉清零、56px 精简顶栏与 4 分组可折叠侧栏重构、`⌘K` 全局命令面板以及 6 大核心页面视觉升级（本次不开发营销官网首页）。

---

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 亮/暗双主题无缝切换与设计 Token 纯净落地（Priority: P1）

测开工程师打开 `/admin/` 默认进入清透舒适的浅色白昼模式（柔和蓝灰画布、纯白轻阴影卡片、深海蓝正文与理性靛蓝主色），也可以在顶栏一键切换到深海蓝黑夜间模式或跟随系统外观；刷新页面首帧无黑/白屏闪烁，且全站零残留旧版纯黑荧光橙与 `SableOS` 品牌痕迹。

**Why this priority**: 解决当前纯黑死暗单主题、白天糊成一团、高饱和橙色眼疲劳与裸写 Hex 无法换肤的根本痛点。

**Independent Test**: 首次无缓存打开 `/admin/` 显示浅色模式；依次切换深色/跟随系统/浅色并强制刷新页面均无闪烁；静态扫描脚本确认组件层零硬编码色值，对比度自动检测在亮/暗两套主题下均达标，且旧品牌关键字残留为 0。

**Acceptance Scenarios**:

1. **Given** 首次打开 `/admin/` 且本地无主题偏好，**When** 页面渲染完成，**Then** 默认生效浅色主题，画布、卡片、边框、正文与品牌色完全符合 `DESIGN.md` Light 规格。
2. **Given** 用户点击顶栏主题切换器选中「深色」并刷新浏览器，**When** 页面重新加载，**Then** 首帧即呈现深海蓝黑模式（非死黑 `#000`），无白屏闪一下再变黑的 FOUC 现象。
3. **Given** 自动化质量扫描脚本运行，**When** 检查全部非 Token 样式文件与组件模板，**Then** 裸写颜色值违规数为 0，旧 `sable-forge` / `SableOS` / `CORE STAGE` 残留数为 0，且所有核心文字与背景组合对比度 ≥ 4.5:1。

---

### User Story 2 - 精简 56px 顶栏、4 分组可折叠侧栏与 `⌘K` 全局命令面板（Priority: P1）

测开工程师不再面对拥挤塞满裸露输入框的顶栏和 16 项无序平铺的侧栏，而是通过清晰的 4 大业务分组导航（支持折叠为图标栏）、顶栏「项目/环境上下文胶囊」与「鉴权盾牌」浮层，以及键盘 `⌘K` / `Ctrl+K` 全局命令面板在几毫秒内直达任意页面或切换全局状态。

**Why this priority**: 顶栏与侧栏是每个页面都会看到的常驻骨架，直接决定整体现代感与高频操作效率。

**Independent Test**: 在 `1440px`、`1280px`、`768px`、`390px` 四种视口验证顶栏与侧栏无拥挤截断和横向滚动条；点击上下文胶囊修改项目/环境、点击鉴权盾牌设置令牌均生效；按 `Ctrl+K` 或 `⌘K` 打开命令面板，用方向键+回车跳转页面、按 `Esc` 关闭。

**Acceptance Scenarios**:

1. **Given** 用户位于任意控制台页面，**When** 查看左侧导航，**Then** 导航清晰分为「工作台 / 测开流水线 / 智能体与能力 / 治理与观测」4 组，支持一键折叠为精简图标栏（带悬停提示），且无重复图标。
2. **Given** 用户需要切换项目/环境或更新访问令牌，**When** 点击顶栏「`project / env` 上下文胶囊」或「鉴权盾牌」，**Then** 弹出轻量浮层完成修改与验证，顶栏本身不常驻多个裸露原生文本框。
3. **Given** 用户按下 `⌘K` 或 `Ctrl+K`，**When** 输入“评测”或“工作流”并按回车，**Then** 立刻导航到目标页面；按 `Esc` 关闭面板并恢复焦点。

---

### User Story 3 - 6 大核心业务页面现代视觉升级与统一组件体系（Priority: P2）

测开工程师在总览、工作流、评测中心、会话调试、知识库与审计/工具 6 大高频页面中，获得高度一致的现代工程视觉语言：总览 Bento 指标网格、工作流可视化节点流水线状态条 + Warp 块状运行轨迹、评测门禁 Hero 横幅与基线变化对比卡、高可读对话流（含截图灯箱与 JSON 折叠卡）、知识库分段切换与分数进度条、以及粘性表头 + 侧滑详情抽屉的高密度审计表。

**Why this priority**: 将 `DESIGN.md` 的审美优势真正落地到测开每天盯得最久的 6 个核心工作台页面。

**Independent Test**: 在亮/暗双主题下依次巡检 6 大页面，确认所有数值列对齐无抖动、状态均具备图标/文字双重表达、长 JSON/日志收进代码块或抽屉不撑爆表格行高、且无外部 CDN 请求。

**Acceptance Scenarios**:

1. **Given** 打开 `/admin/workflows` 查看某次运行详情，**When** 观察节点执行区域，**Then** 顶部以横向节点状态条区分确定性工具（蓝）、AI 推理（紫）与门禁（琥珀），点选节点下方以块状轨迹与格式化 JSON 块呈现输出。
2. **Given** 打开 `/admin/evals` 查看评测运行结果，**When** 门禁通过或阻断，**Then** 顶部展示带 3px 左侧语义色饰条的裁决横幅、4 张带基线 `Δ` 徽章的等宽数字 KPI 卡，以及可展开的裁判得分明细。
3. **Given** 打开 `/admin/sessions` 进行图文与结构化调试，**When** 收到长回复、代码、截图或 JSON，**Then** 正文行宽控制在舒适阅读范围，图片可点击灯箱放大，代码块带语言头与一键复制。
4. **Given** 在 `/admin/audit` 或 `/admin/tools` 查看大段入参或报错，**When** 点击单行详情，**Then** 表格保持紧凑 44px 行高与粘性表头，完整结构化数据在右侧滑出抽屉展示。

---

### Edge Cases

- 开启操作系统「减弱动态效果（`prefers-reduced-motion: reduce`）」时，全站过渡与抽屉滑入时长降为 `0ms`，不得强制播放动画。
- 窄屏手机/平板（`390px` / `768px`）下，侧栏自动收为抽屉式导航，顶栏隐藏次要提示文本，`scrollWidth <= innerWidth` 零横向溢出。
- 后端返回 `401` 未认证错误时，顶栏鉴权盾牌自动转为琥珀警示态，点击可直接弹出令牌输入面板。
- 离线无外网环境打开 `/admin/`，网络面板零外部 CDN/字体/脚本请求，全部样式、图标与字体本地秒开。

---

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: 系统 MUST 建立三层 `--qos-*` 语义 Design Token 体系（基础色板/字阶/间距/圆角、Light 默认语义层、Dark 深海夜航语义层），精确遵循 `DESIGN.md §2–§5` 规格。
- **FR-002**: 除 Token 定义目录外，所有前端样式文件与组件样式块 MUST 零硬编码裸色值（`#xxx`、`rgb()`、`rgba()`），并由自动化测试脚本作为 CI 门禁守护。
- **FR-003**: 系统 MUST 支持 `light`（默认）/ `dark` / `system` 三态主题切换并持久化到本地存储，同时在 HTML 入口首帧前注入防闪烁同步脚本。
- **FR-004**: 亮色与暗色两套主题下的全部正文、次级文字与状态标签颜色组合 MUST 满足 WCAG 2.1 AA 对比度标准（常规文字 ≥ 4.5:1，大标题与非文本边框 ≥ 3:1），且不得仅凭颜色传递状态含义。
- **FR-005**: 系统 MUST 彻底移除遗留 `sable-forge` 图标、`SableOS` 与 `CORE STAGE` 文本，替换为 `DESIGN.md §3` 定义的 QualityOS 几何质检盾徽 SVG 及配套 `favicon.svg`。
- **FR-006**: 顶栏 MUST 瘦身为 56px 现代结构，去除裸露原生文本框，整合面包屑、`⌘K` 命令面板触发器、项目/环境上下文胶囊 Popover、鉴权盾牌 Popover、三态主题切换、语言切换与健康指示灯。
- **FR-007**: 左侧导航栏 MUST 按「工作台 / 测开流水线 / 智能体与能力 / 治理与观测」4 大业务分组排布，支持折叠为 64px 图标栏，并全站统一 1.6px 线性内联 SVG 图标集（禁用 Emoji 充当功能图标，无同层重复图标）。
- **FR-008**: 系统 MUST 提供键盘驱动的全局命令面板（`⌘K` / `Ctrl+K` 打开，`↑`/`↓` 选择，`Enter` 执行，`Esc` 关闭），覆盖全部页面直达与主题/语言/刷新快捷命令。
- **FR-009**: 系统 MUST 沉淀并全站复用公共原子组件（`UiButton`、`UiDrawer`、`UiModal`、`UiSegmented`、`UiCodeBlock`、`UiCommandPalette`、`UiThemeToggle` 与升级后的 `StatusChip`、`AppIcon`）。
- **FR-010**: 6 大核心页面（总览、工作流、评测中心、会话调试、知识库、审计与工具）MUST 按 `DESIGN.md` 与 `Q11 §5` 完成现代视觉重构，包括 Bento 网格、可视化 DAG 状态条、Warp 块状轨迹、门禁 Hero 横幅、粘性表头与 `tabular-nums` 等宽对齐。
- **FR-011**: 全部页面 MUST 在 `1440px`、`1280px`、`768px`、`390px` 四档视口下零横向溢出，满足键盘 `:focus-visible` 焦点环、`aria-label` 与 `prefers-reduced-motion: reduce` 规范。
- **FR-012**: 构建产物 MUST 保持零外部 CDN 依赖（零外链字体/脚本/图片）并同步输出至 `qualityos-web/src/main/resources/static/admin/**`，且不开发对外营销官网首页。

### Key Entities

- **ThemePreference**: 用户主题偏好枚举（`light | dark | system`）与解析后的活动主题（`light | dark`），持久化于浏览器本地存储。
- **CommandAction**: 全局命令面板条目，包含唯一标识、分组、中英文标题、搜索关键词、快捷键提示与执行回调。
- **NavigationGroup**: 侧边栏分组模型，包含分组标题键与有序菜单项集合（路径、图标名、标签键）。

---

## Assumptions & Scope Boundaries

- **只做 `/admin/` 控制台重构，不开发对外营销官网首页**：需要 WebGL/3D/强动效的高端官网归属 Phase 5 独立仓库 `qualityos-docs`（详见 `DESIGN.md §10`）。
- **推荐与 Q10 的执行顺序**：可先实施 Q10 再由 Q11 统一换肤，或先落 Q11 的 Phase 1–2（Token + 壳层 + 原子组件）再实施 Q10，两条路径均保持完全兼容。
- 不引入 Element Plus / Ant Design Vue / Tailwind 运行时 CDN 等重型依赖，坚持轻量零外链单 Jar 内嵌路线。

---

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 自动化静态门禁检测裸写色值违规数 = `0`、旧品牌残留数 = `0`、外链 CDN 引用数 = `0`。
- **SC-002**: Light 与 Dark 两套主题的核心语义文字/背景配色组合 100% 通过 WCAG 2.1 AA（≥ 4.5:1）自动校验。
- **SC-003**: 四档目标视口（`1440` / `1280` / `768` / `390`）下全部核心页面横向溢出页面数 = `0`。
- **SC-004**: 用户通过 `⌘K` 命令面板在 2 秒内可键盘直达任意控制台页面，切换浅/深主题无首屏闪烁。
- **SC-005**: 全量前端测试、TypeScript 检查、生产构建与后端 Maven 14 模块全量门禁 100% 绿灯，且 Q01–Q10 既有功能零回归。
