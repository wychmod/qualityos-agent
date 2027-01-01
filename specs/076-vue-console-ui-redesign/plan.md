# Implementation Plan: Vue 3 管理台视觉与交互设计系统重构（Q11）

**Branch**: `076-vue-console-ui-redesign` | **Date**: 2027-01-02 | **Spec**: [spec.md](./spec.md)  
**Input**: `specs/076-vue-console-ui-redesign/spec.md`, `docs/requirements/qualityos/Q11-vue-console-ui-redesign.md`, and `DESIGN.md`

---

## Summary

纯前端设计系统与视觉交互重构（**零 Java 业务改动、零数据库迁移**），把 `qualityos-web/src/main/frontend/` 从旧版 `SableOS` 纯黑荧光橙单主题全面升级为符合 `DESIGN.md`（配方 2：Stripe Dashboard + Linear + Warp）的现代 **Light 默认 + Dark 深海夜航**双主题控制台：
1. 重建三层 `--qos-*` Token 架构（`primitives.css` / `semantic-light.css` / `semantic-dark.css`），同步新增 `index.html` 防闪烁主题初始化脚本与全新 QualityOS 盾徽 `favicon.svg`。
2. 沉淀公共原子组件（`UiButton`、`UiDrawer`、`UiModal`、`UiSegmented`、`UiCodeBlock`、`UiCommandPalette`、`UiThemeToggle`）并补齐统一 1.6px 线性 `AppIcon` SVG 图标集。
3. 重构 `AdminLayout.vue`（56px 瘦身顶栏 + 上下文胶囊 Popover + 鉴权盾牌 Popover + `⌘K` 全局命令面板 + 4 分组可折叠侧栏）与 6 大核心页面（总览、工作流、评测中心、会话、知识库、审计与工具），并清扫全部页面中的裸写 Hex 色值。
4. 在 `scripts/` 落地 4 项自动化设计门禁测试（零裸写色值扫描、WCAG AA 对比度计算校验、旧品牌资产清零扫描、构建产物零外链 CDN 扫描），执行 `npm ci && npm run test && npm run build` 同步产出至 `qualityos-web/src/main/resources/static/admin/**` 并过全量 `mvn -B clean verify`。

---

## Technical Context

**Frontend Stack**: Vue 3.5.13, Vue Router 4.5.0, TypeScript 5.7.2, Vite 6.0.5  
**Styling Approach**: 原生模块化 CSS Custom Properties（`--qos-*`），零第三方 CSS/UI 框架膨胀，零外链 CDN  
**Testing**: Node 原生测试 (`node --test scripts/*.test.mjs`) + TypeScript 检查 (`vue-tsc --noEmit`) + Vite 构建 + 后端全量门禁 (`mvn -B clean verify`)  
**Target Platform**: 内嵌于 `qualityos-boot-0.2.0.jar` 的 `/admin/**` 单机/内网调试控制台（响应式覆盖 `1440 / 1280 / 768 / 390`）  
**Scope Boundary**: 仅重构 `/admin/` 控制台页面；**不开发对外营销官网首页**（留待 Phase 5 `qualityos-docs` 独立建仓）。

---

## Constitution Check

*GATE: Checked against `.specify/memory/constitution.md` (v1.0.1) & `AGENTS.md` hard constraints.*

| 原则 / 门禁 | 核对结果 | 说明 |
| --- | --- | --- |
| **I. JDK 21 + Spring Boot 3.x 单体 Fat JAR** | PASS | 纯前端静态产物打包入 `qualityos-web/src/main/resources/static/admin/**`，零外部中间件或 CDN 依赖 |
| **II–VII. 运行时内核与安全红线** | PASS | 不修改任何后端 ReAct/Provider/Tool/Sandbox/审计契约 |
| **VIII. 范围收敛** | PASS | 严守控制台调试面定位，不塞入官网营销页或重型多人 TMS |
| **IX. 可演示与全量门禁** | PASS | 每个阶段均可浏览器实机验证 Light/Dark 双主题，并通过静态扫描 + `mvn -B clean verify` |

*Post-design re-check*: 无任何宪章偏离。

---

## Project Structure

### Documentation (this feature)

```text
specs/076-vue-console-ui-redesign/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── checklists/
│   └── requirements.md
├── contracts/
│   └── design-system-token-contract.md
└── tasks.md
```

### Source Code (affected paths)

```text
qualityos-web/src/main/frontend/
├── index.html                                # 新增 FOUC-free 主题同步脚本，更新 theme-color 与中文标题
├── public/favicon.svg                        # 替换为 QualityOS 几何质检盾徽 SVG
├── src/
│   ├── composables/
│   │   ├── useTheme.ts                       # 新增：light/dark/system 三态切换与 matchMedia 监听
│   │   └── useCommandPalette.ts              # 新增：⌘K / Ctrl+K 全局命令面板状态与命令注册
│   ├── styles/
│   │   ├── tokens/
│   │   │   ├── primitives.css                # 新增：字阶、间距、圆角、动效、z-index
│   │   │   ├── semantic-light.css            # 新增：DESIGN.md Light 默认完整 --qos-* 变量
│   │   │   └── semantic-dark.css             # 新增：DESIGN.md Dark 深海夜航完整 --qos-* 变量
│   │   ├── tokens.css                        # 聚合导入 tokens/*.css 并保留过渡别名映射直至全站清零
│   │   ├── base.css                          # 全部切换为 --qos-*，加入 tabular-nums 与 reduced-motion 兜底
│   │   ├── layout.css                        # 更新 56px 顶栏、236/64px 侧栏、现代卡片圆角与轻阴影
│   │   ├── actions.css                       # 全部切换为 --qos-*，去除硬编码 #080808/#484848
│   │   ├── forms.css                         # 全部切换为 --qos-*，去除硬编码 #080808/#0b0b0b/#454545/#fca5a5
│   │   ├── chips.css                         # 统一语义胶囊（图标/圆点 + Soft 浅底 + 高对比文字）
│   │   ├── alerts.css / dialog.css / states.css / motion.css
│   ├── components/
│   │   ├── AdminLayout.vue                   # 56px 瘦身顶栏、上下文胶囊、鉴权盾牌、4 分组可折叠侧栏、新盾徽 Logo
│   │   ├── AppIcon.vue                       # 统一 1.6px 线性 SVG 图标库（补齐各导航与功能无重复图标）
│   │   ├── UiButton.vue                      # 新增
│   │   ├── UiDrawer.vue                      # 新增
│   │   ├── UiModal.vue                       # 新增
│   │   ├── UiSegmented.vue                   # 新增
│   │   ├── UiCodeBlock.vue                   # 新增（等宽 JSON/YAML 展示 + 一键复制）
│   │   ├── UiCommandPalette.vue              # 新增（⌘K 键盘搜索跳转）
│   │   └── UiThemeToggle.vue                 # 新增（浅色/深色/系统三态）
│   └── pages/
│       ├── OverviewPage.vue                  # Stripe 风格 Bento 指标网格 + 连通矩阵 + 测开快捷入口
│       ├── WorkflowsPage.vue                 # DAG 节点流水线状态条 + Warp 块状轨迹 + 抽屉
│       ├── EvalPage.vue                      # 门禁 Hero 横幅 + 4 基线对比 KPI + 裁判得分拆解
│       ├── SessionsPage.vue                  # 760px 舒适阅读对话流 + 截图灯箱 + 悬浮输入盒
│       ├── KnowledgePage.vue                 # Segmented 双 Tab + 过滤条 + 分数进度条卡片
│       ├── AuditPage.vue & ToolsPage.vue     # 粘性表头 + 44px 行高 + tabular-nums + 详情抽屉
│       └── *.vue                             # 其余页面同步清除裸写色值并复用 --qos-*
└── scripts/
    └── design-system-gates.test.mjs          # 新增：TC-Q11-01/03/04/08 自动化静态与对比度门禁测试

qualityos-web/src/main/resources/static/admin/ # npm run build 同步入库
```
