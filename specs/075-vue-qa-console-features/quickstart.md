# Quickstart Validation Guide: Vue 3 测开调试控制台全功能补齐（Q10）

## 1. Prerequisites
- JDK 21, Maven 3.9+, Node.js 20+
- Working directory: repository root (`d:\idea\sableos`)

## 2. Frontend Unit Tests & Production Build
```powershell
Set-Location qualityos-web\src\main\frontend
npm ci
npm run test
npm run build
Set-Location ..\..\..\..
```
**Expected**:
- `npm run test` 全部通过（含 `qa-console.test.mjs`）。
- `vue-tsc --noEmit` 0 错误，`vite build` 将最新静态产物输出至 `qualityos-web/src/main/resources/static/admin/**`。

## 3. Backend Full Gate & Fat JAR Build
```powershell
mvn -B spotless:apply
if ($LASTEXITCODE -eq 0) { mvn -B clean verify }
```
**Expected**:
- 14 模块全绿，`EvalApiQuerySecurityTest` 通过（正向 `200` + 负向 `401`/`403`/`404`）。
- `qualityos-boot/target/qualityos-boot-0.2.0.jar` 构建成功。

## 4. End-to-End Browser Smoke Walkthrough
```powershell
$env:QUALITYOS_SECURITY_TOKENS_0_ID    = "local"
$env:QUALITYOS_SECURITY_TOKENS_0_TOKEN = "local-dev-token-123456"
java -jar qualityos-boot\target\qualityos-boot-0.2.0.jar serve
```
在浏览器依次验证：
1. `http://127.0.0.1:8080/admin/workflows`：点击「注册工作流」测试非法 YAML 报错；启动内置工作流查看轮询、取消/续跑与子运行跳转。
2. `http://127.0.0.1:8080/admin/evals`（直接刷新 F5 应不 404）：导入内置登录示例评测集、展开题目列表、发起一次评测（空裁判验证 `SKIPPED`）与带基线评测验证门禁横幅和 KPI。
3. `http://127.0.0.1:8080/admin/knowledge`：在「测开领域知识库」导入 PRD 文档并搜索错误码，切回「通用知识库」验证无回归。
4. `http://127.0.0.1:8080/admin/operations`：切换「运行详情 / Webhook 投递 / 测试证据归档」三 Tab，验证证据预览与下载。
5. `http://127.0.0.1:8080/admin/sessions`：选择 `qa.test_cases.v1` 与异步提交入口。
6. 顶栏切换 `project / env`，确认全部新页面即时刷新且无旧项目数据残留。
