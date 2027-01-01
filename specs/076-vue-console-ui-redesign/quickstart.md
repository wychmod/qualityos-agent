# Quickstart Validation Guide: Vue 3 管理台视觉与交互设计系统重构（Q11）

## 1. Run Frontend Design System Gates & Build
```powershell
Set-Location qualityos-web\src\main\frontend
npm ci
npm run test
npm run build
Set-Location ..\..\..\..
```
**Expected**:
- `design-system-gates.test.mjs` 全部通过（零裸写色值、WCAG AA ≥ 4.5:1、旧品牌清零、零外链 CDN）。
- `vue-tsc --noEmit` 0 错误，`vite build` 产物写入 `qualityos-web/src/main/resources/static/admin/**`。

## 2. Full Maven Verify & Fat JAR Smoke
```powershell
mvn -B clean verify
py -3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar
```
**Expected**: 14 模块全绿，`verify.py` 输出 `PASS`。

## 3. Visual & Responsive Walkthrough (Light + Dark)
启动本地服务：
```powershell
$env:QUALITYOS_SECURITY_TOKENS_0_ID    = "local"
$env:QUALITYOS_SECURITY_TOKENS_0_TOKEN = "local-dev-token-123456"
java -jar qualityos-boot\target\qualityos-boot-0.2.0.jar serve
```
访问 `http://127.0.0.1:8080/admin/` 逐项核对：
1. 默认首屏进入 **Light 浅色模式**（`#F7F9FC` 画布 + `#FFFFFF` 卡片 + `#0A2540` 深海蓝字 + `#635BFF` 靛蓝主色 + QualityOS 盾徽）。
2. 切到 **Dark 深海夜航模式** 并刷新页面，核对无 FOUC 白屏闪烁、边框清晰、零纯黑 `#000000`。
3. 顶栏点击 `project / env` 胶囊与鉴权盾牌 Popover 均正常；按 `Ctrl+K` / `⌘K` 测试键盘跳转与 `Esc` 关闭；侧栏 4 大分组支持折叠/展开。
4. 在 Chrome DevTools 分别切换 `1440×900`、`1280×800`、`768×1024`、`390×844` 视口巡检总览、工作流、评测中心、会话、知识库、审计页，验证无横向滚动条、无截断重叠，并截取 Light + Dark 对比留证写入 `acceptance-report.md`。
