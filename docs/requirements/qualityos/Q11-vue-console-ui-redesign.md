# PRD-Q11：Vue 3 管理台视觉与交互设计系统重构（落地 QualityOS `DESIGN.md`：Stripe + Linear + Warp 体系）

> **本 PRD 是干什么的（一句话总结）**：先对当前内嵌 Vue 3 管理台进行彻底的视觉与交互代码走查（RE 审计），再严格落地根目录全局设计宪章 **[DESIGN.md](../../../DESIGN.md)**（OpenDesign 标准，选定**配方 2：Stripe Dashboard + Linear + Warp**，原生支持 **Light 默认白昼 + Dark 深海夜航** 双主题），完成三层 `--qos-*` Design Token 体系建设、旧 `SableOS` 品牌清零、顶栏/分组侧栏/`⌘K` 命令面板重构与 6 大核心页面视觉升级。
>
> **范围边界确认（仅限控制台，不开发营销官网首页）**：本仓库内置 Vue 前端定位为 **`/admin/` 调试与运维控制台**（默认直达「系统总览」与 Agent/工作流/评测等业务操作页），**本次不开发对外营销首页/官网**；需要 WebGL/3D/强动效的高端官网已规划至 Phase 5 独立建仓 `qualityos-docs`，届时必须重新对照 [DESIGN.md §10](../../../DESIGN.md#10-benchmark-reference-directory必读参考网站清单--开发前必须重新对照) 中的高端参考网站清单（Stripe / Factory / Resend / Raycast / hellocode.fun / jiejoe.com / Awwwards）专项设计。

---

## 1. 现有 Vue 页面视觉与 UX 深度 Review（RE 审计报告）

经逐文件审查 `qualityos-web/src/main/frontend/src/styles/*.css`、`components/AdminLayout.vue` 及主要页面源码，当前控制台在“能用”层面已完成基建，但在**现代审美、视觉层次、长时间阅读舒适度与产品专业感**上存在 6 大明确短板：

### 1.1 实查问题清单（定位到源码）

| # | 问题类别 | 源码实证 | 实际观感与体验影响 |
| --- | --- | --- | --- |
| **R1** | **纯黑极暗单主题、层次坍塌、无浅色模式** | [tokens.css](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/styles/tokens.css) 强制 `color-scheme: dark`，背景纯黑 `--bg: #000000`，侧栏 `#070707`，卡片 `#0d0d0d`，抬升层 `#111111` | 白天办公屏下纯黑与极暗灰对比微弱、卡片发虚糊成一块；长时间看测试用例、JSON、报告极易眼疲劳，且无法切浅色 |
| **R2** | **高饱和旧品牌橙色 + 遗留旧 SableOS 资产** | [tokens.css](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/styles/tokens.css) `--accent: #f97316`；[AdminLayout.vue](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/components/AdminLayout.vue#L172-L180) 仍保留 `id="sable-forge"` 金橙旧 Logo，侧栏底部写死 `CORE STAGE / 单机运行时` | 纯黑配荧光橙视觉刺激过强，像极客玩具而非专业质量基础设施；旧品牌符号尚未彻底切换为 QualityOS |
| **R3** | **顶栏严重拥挤且原生输入框裸露** | [AdminLayout.vue](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/components/AdminLayout.vue#L186-L246) 64px 顶栏右侧塞入 7 项控件，`.scope-field__input` 与 `.token-field__input` 未复用 `.input` 样式 | 1280px/1366px 常见笔记本屏下拥挤错位；3 个常驻输入框占满头部视觉重心，粗糙杂乱 |
| **R4** | **左侧导航 14→16 项无分组平铺** | [AdminLayout.vue](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/components/AdminLayout.vue#L32-L47) 所有菜单项无分类、无分组标题平铺，`Agents` 与 `人格库` 共用同一图标 | 叠加 `评测中心` 后成为超长扁平列表，新手难分主次，扫描效率低 |
| **R5** | **硬编码裸色值散落多处，无法统一换肤** | [forms.css](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/styles/forms.css#L43) 硬编码 `#080808` / `#0b0b0b` / `#454545` / `#fca5a5`；[actions.css](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/styles/actions.css#L27) 硬编码 `#080808` / `#484848`；[AdminLayout.vue](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/components/AdminLayout.vue#L438) 硬编码 `#86efac` / `#fca5a5` | 绕过语义变量直接写死暗色 Hex，无法扩展浅色主题，视觉规范持续漂移 |
| **R6** | **测开专业场景表现力与排版细节欠缺** | 全站单一 `4px` 圆角、零阴影层次；缺 `tabular-nums` 等宽数字对齐；工作流/评测/审计缺少直观流水线步骤条、Warp 块状轨迹与结构化 JSON 折叠块 | 数值列参差不齐，大段日志和 JSON 难以快速定位根因 |

---

## 2. 目标设计体系（严格对齐全局 `DESIGN.md`）

本 PRD 作为全局 **[DESIGN.md](../../../DESIGN.md)**（OpenDesign 标准）在 `qualityos-agent` Vue 3 控制台的首个落地实现，严格遵守其 **配方 2（Stripe + Linear + Warp）** 视觉契约：

- **默认浅色主战场（Stripe Dashboard + Linear Light）**：
  - 画布 `--qos-bg-canvas: #F7F9FC`、顶栏/侧栏 `--qos-bg-chrome: #FFFFFF`、主卡片 `--qos-surface-1: #FFFFFF`（配细腻双层轻投影 `0 2px 5px rgba(10,37,64,0.04)`）、发丝边框 `#E3E8EE`。
  - 文字主色采用 Stripe 经典深海蓝黑 `--qos-text-primary: #0A2540`（柔和锐利）、次级 `#425466`。
  - 品牌主色 `--qos-brand: #635BFF`（理性靛蓝），信号色严格分工：通过绿 `#0E9F6E`、阻断红 `#DF1B41`、告警琥珀 `#C27803`、AI/裁判紫 `#7C3AED`、工具/信息蓝 `#0284C7`。
- **原生深色夜航模式（Dark Mode）**：
  - 彻底淘汰纯黑 `#000000`，采用深海蓝黑三层阶梯：`#0E131F` → `#131A29` → `#172033` → `#1E2940`，顶部极细 1px 银白高光 `inset 0 1px 0 rgba(255,255,255,0.05)`，主色提亮为 `#7A73FF`，保证暗室长时间看日志与覆盖率极其护眼。
- **一脉双态边界**：
  - 控制台核心工作区（表格/表单/工作流/评测/审计）严格保持**Focus 耐看态**（零背景极光干扰）；
  - 仅在总览页顶部引导卡/空态欢迎区允许克制使用极轻的 Stripe 氛围微光，与未来 `qualityos-docs` 官网视觉呼应。
- **离线轻量化约束**：零外部 CDN 字体/脚本/图片；不引入重型第三方 UI 组件库，保持纯 Vue 3 + TypeScript + 模块化 CSS Tokens + 1.6px 线性内联 SVG 图标集。

---

## 3. 设计 Token 架构与主题切换实现

### 3.1 Token 目录拆分
重构 `qualityos-web/src/main/frontend/src/styles/`：
- `tokens/primitives.css`：基础色阶、字阶、间距（4px 倍数）、圆角（4/6/8/12/999px）、动效、z-index。
- `tokens/semantic-light.css`：`:root, [data-theme="light"]` 全套 `--qos-*` 语义变量（默认生效）。
- `tokens/semantic-dark.css`：`[data-theme="dark"]` 全套深海夜航 `--qos-*` 语义变量。
- 清扫全站所有 `.css` 与 `.vue` `<style>` 中的裸写 `#xxx` / `rgb()` / `rgba()`，100% 改为引用 `--qos-*`。

### 3.2 三态主题切换与首屏防闪烁（FOUC-free）
- 顶栏提供 `浅色 / 深色 / 跟随系统` 切换器，持久化至 `localStorage("qualityos.theme")`。
- 在 `index.html` `<head>` 内嵌极小同步脚本，首帧渲染前即写入 `document.documentElement.dataset.theme`，彻底杜绝刷新闪烁。

---

## 4. 全局壳层与信息架构（IA）重构

### 4.1 顶栏瘦身（64px → 56px）

```text
[ 折叠按钮 ] [ QualityOS 盾徽 / Agent ] / [ 面包屑：测开流水线 / 工作流 ]
            [ ⌘K 跳转页面、搜索 Run 或用例... ]
[ 胶囊: demo / fat ▾ ] [ 🛡 已鉴权 ] [ ☀/🌙 ] [ 中/EN ] [ ● 运行正常 ] [ ↻ ]
```

- **品牌标识焕新**：删除 `sable-forge` SVG，换为 `DESIGN.md §3` 定义的 **QualityOS 几何质检盾徽 SVG**；侧栏底部改为 `QualityOS · Agent Runtime` + 版本号。
- **上下文胶囊**：将原 2 个裸露文本框收敛为单个胶囊（`projectId / env ▾`），点击弹 Popover 编辑并支持最近作用域快捷切换。
- **鉴权盾牌**：替代常驻密码框——已设 Token 绿盾、未设或 401 琥珀提示，点击弹 Popover 输入/显隐/清空。
- **`⌘K` / `Ctrl+K` 命令面板**：支持键盘方向键 + 回车直达全部页面、切换主题/语言或触发刷新。

### 4.2 左侧导航栏 4 大业务分组（`236px` 展开 / `64px` 图标折叠）
1. **工作台**：`系统总览`、`会话调试`
2. **测开流水线**：`工作流`、`评测中心`（Q10）、`知识库`
3. **智能体与能力**：`Agents`、`人格库`、`工具与 MCP`、`记忆`
4. **治理与观测**：`运行与证据`、`审计查询`、`沙箱白名单`、`Hook 规则`、`定时任务`、`通知渠道`

---

## 5. 6 大核心页面视觉改版蓝图

| 页面 | 视觉与布局升级重点 |
| --- | --- |
| **1. 系统总览 (`OverviewPage`)** | 升级为 **Stripe 风格轻阴影 Bento 网格**：顶部 4 张清晰 KPI 卡（去除生硬 `01 / INSTANCE` 机械编号，使用 `tabular-nums`）；中区双列「Provider 连通矩阵（含延迟条与状态胶囊）」+「测开快捷入口」；底区展示最近工作流与评测门禁态势 |
| **2. 工作流 (`WorkflowsPage`)** | 顶部紧凑定义卡片 + 主按钮「注册工作流」；下方左列表 + 右详情双栏；详情内嵌 **可视化 DAG 节点流水线状态条**（蓝标 `TOOL` / 紫标 `AI` / 琥珀 `GATE`）+ 右侧 **Warp 风格块状执行轨迹** 与 JSON 折叠块 |
| **3. 评测中心 (`EvalPage`)** | 顶部 **门禁裁决 Hero Banner**（左 `3px` 绿/红粗饰条 + 阻断原因胶囊）；下方 4 列基线对比 KPI 卡（数值 + `↑/↓ Δ` 徽章）；可展开高密度题目断言表 + LLM 裁判 `criteria` 进度条打分抽屉 |
| **4. 会话调试 (`SessionsPage`)** | 现代三栏对话工作区：左侧精简会话列表；中间高可读消息流（最大行宽 `760px`、代码块带语言头与复制按钮、多模态截图缩略图网格 + 点击灯箱放大、结构化 JSON 折叠卡片）；底部悬浮圆角输入盒（集成传图、Schema 下拉、异步开关）；右侧可收起运行轨迹与 Todo 抽屉 |
| **5. 知识库 (`KnowledgePage`)** | 顶部 **Segmented Control** 切换「测开领域知识库 / 通用知识库」；统一筛选条（搜索 + `QaDocType` 胶囊 + 版本）；检索结果卡片化展示相关性分值进度条与高亮上下文 |
| **6. 审计与工具 (`AuditPage` / `ToolsPage`)** | 粘性表头 + 紧凑 44px 行高 + `tabular-nums` 右对齐耗时/Token；复杂入参/错误堆栈统一收进右侧 `480px–640px` 滑出抽屉，不撑爆表格 |

---

## 6. 公共原子组件沉淀

在 `src/components/` 统一建设并全站复用：
- `UiButton`（`primary / secondary / ghost / danger` × `sm / md` + Loading 防重）
- `UiBadge / StatusChip`（图标/圆点 + 文字，禁止单靠颜色传义）
- `UiDrawer` & `UiModal`（统一遮罩、`Esc` 关闭、焦点陷阱、`role="dialog"`）
- `UiSegmented`、`UiCodeBlock`（JSON/YAML 格式化与一键复制）、`UiCommandPalette`（`⌘K`）、`UiThemeToggle`
- 完整 1.6px 线性 `AppIcon` SVG 图标集（禁用 Emoji 充当功能图标）。

---

## 7. Harness 验收标准（全部通过方可视为完成）

### 7.1 视觉、主题与无障碍验收用例（`TC-Q11-01` ~ `TC-Q11-08`）

| 编号 | 验收项 | 自动化或客观验证判据 |
| --- | --- | --- |
| **TC-Q11-01** | **零裸写色值门禁（Token 纯度）** | `scripts/` 新增静态扫描测试：除 `src/styles/tokens/` 外，所有 `.css` 与 `.vue` 样式块中**不得出现裸写 `#xxx` / `rgb()` / `rgba()` 硬编码色值** |
| **TC-Q11-02** | **Light 默认 + Dark 深海双主题切换与防闪烁** | 首屏默认 `light`（`#F7F9FC` / `#0A2540` / `#635BFF`）；切换 `light / dark / system` 正确写入 `localStorage` 与 `html[data-theme]`；刷新首帧零 FOUC 闪烁 |
| **TC-Q11-03** | **WCAG 2.1 AA 对比度自动校验** | 脚本校验 `semantic-light.css` 与 `semantic-dark.css` 全部（文字/状态色 vs 对应表面底色）组合对比度均 **≥ 4.5:1**（大标题/非文本边框 ≥ 3:1） |
| **TC-Q11-04** | **旧品牌资产清零** | 全局检索前端源码确认 `sable-forge`、`SableOS`、`CORE STAGE` 残留数为 `0`；新 QualityOS 盾徽在亮/暗主题均清晰可辨 |
| **TC-Q11-05** | **导航分组、顶栏瘦身与 `⌘K` 面板** | 侧栏 4 大分组且支持折叠；顶栏无裸露原生输入框；上下文胶囊与鉴权盾牌 Popover 可用；`⌘K` / `Ctrl+K` 支持键盘导航跳转与 `Esc` 关闭 |
| **TC-Q11-06** | **四档响应式零横向溢出** | 在 `1440×900`、`1280×800`、`768×1024`、`390×844` 四种视口下核查所有核心页：`scrollWidth <= innerWidth`，顶栏与按钮组无重叠截断 |
| **TC-Q11-07** | **键盘可达性与减弱动效支持** | 全交互元素具备 `:focus-visible` 焦点环、纯图标按钮具 `aria-label`、抽屉/弹窗支持 `Esc` 关闭；`prefers-reduced-motion: reduce` 时动画归零 |
| **TC-Q11-08** | **零外部 CDN 与产物体积守卫** | 构建产物 `qualityos-web/src/main/resources/static/admin/**` 中不得出现任何 `http://` / `https://` 外链字体或 CDN 引用 |

### 7.2 全局统一 Harness 门禁（H1–H5）

- **H1 · 静态与类型门禁**：`vue-tsc --noEmit` 0 错误；Token 裸色值扫描与外链 CDN 扫描 0 违规；后端 `mvn -B spotless:check` 全绿。
- **H2 · 自动化测试**：前端 `npm run test` 全绿；后端 `mvn -B clean verify` 全绿（Failures = 0、Errors = 0）。
- **H3 · 前端构建入库**：执行 `npm ci && npm run build` 同步产出到 `qualityos-web/src/main/resources/static/admin/**`，打包 Fat JAR 实测 `/admin/` 亮/暗双主题正常。
- **H4 · 视觉留证**：验收报告附总览、工作流、评测中心、会话、知识库 5 页在 **Light + Dark** 双主题下的实机截图对比。
- **H5 · 验收留证**：产出 `specs/076-vue-console-ui-redesign/acceptance-report.md` 并同步更新总索引表。
