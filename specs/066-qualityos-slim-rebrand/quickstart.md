# Quickstart & Harness Verification Guide — Q01（042）

本指南对应 PRD-Q01 的 **H1–H5 Harness 验收门禁**与 **TC-Q01-01 ~ TC-Q01-06** 自动化及端到端验收步骤。

## 1. 前置条件

- JDK 21（`java -version` 为 21.x）
- Maven 3.9+（`mvn -v`）
- Node 20+ & npm（用于 `qualityos-web/src/main/frontend` 构建）

## 2. 自动化验收矩阵（H2: TC-Q01-01 ~ TC-Q01-06）

| 用例 ID | 目标测试类 / 命令 | 核心断言 |
| --- | --- | --- |
| **TC-Q01-01** | `QualityOsMigrationV21Test`（`qualityos-storage`） | 真 SQLite + Flyway V1–V21：`team_tasks` / `team_task_dependencies` / `team_task_audit` 不存在；`session_todos`、`runs`、`llm_calls`、`tool_invocations`、`temporary_artifacts` 均完整可读写 |
| **TC-Q01-02** | `MemoryConfigurationTest`（`qualityos-boot`）+ `ScheduleApiControllerTest`（`qualityos-web`） | `memory.backend=mem0` 启动期抛 `IllegalArgumentException` fail-fast；`/api/v1/schedules` 404；`/api/v2/schedules` 200 |
| **TC-Q01-03** | `SessionTodoApiControllerTest` + `JpaSessionTodoStoreTest` + `TodoToolsTest` | `team_tasks` 移除后 `todo_write`、`read_todos` 与 `/api/v1/sessions/{id}/todos` 持久化与恢复全绿 |
| **TC-Q01-04** | `mvn -B clean verify` 全量回归 | 018–040 所有留存核心能力 Surefire + Failsafe 全绿、零失败、零新增跳过 |
| **TC-Q01-05** | Fat JAR 无头 CLI 烟雾（`SingleRunCliIT` + 实跑命令） | 临时目录 `-Dqualityos.root=<tmp>` 执行 `qos-agent init` + `qos-agent run --output json`（Mock Provider）：退出码 0、stdout 为纯净合法 JSON 且含 `traceId`/`runId` |
| **TC-Q01-06** | `npm ci && npm run build` + `AdminConsoleConfigurationTest` + `/admin/` 启动验证 | 前端构建零错误入库；`/admin/` 返回 200 且 HTML 含 `QualityOS`；`/api/v1/system/status` 返回 5 字段信封 |

## 3. 全量门禁实跑命令（H1 + H3）

```powershell
# 1. 重建前端静态产物
Push-Location qualityos-web/src/main/frontend
npm ci
npm run build
Pop-Location

# 2. 格式整理与全量四层门禁 + 全部测试
mvn -B spotless:apply
mvn -B clean verify

# 3. 零旧名残留扫描（预期无任何输出）
$files = Get-ChildItem -Recurse -File -Include *.java,*.xml,*.yaml,*.yml,*.ts,*.vue,*.properties,*.html | Where-Object {
  $_.FullName -notmatch '\\(target|node_modules|specs|docs\\reports|docs\\class copy|static\\admin|\.agents|\.git|\.specify)\\'
}
$files | Select-String -Pattern 'com\.sableos|sableos\.|sableos-|SABLEOS_'

# 4. Fat JAR 无头 CLI 烟雾（临时目录）
$tmp = Join-Path $env:TEMP ("qos-smoke-" + [guid]::NewGuid().ToString("N"))
java -Dqualityos.root="$tmp" -jar qualityos-boot/target/qualityos-boot-0.1.0-SNAPSHOT.jar init
java -Dqualityos.root="$tmp" -jar qualityos-boot/target/qualityos-boot-0.1.0-SNAPSHOT.jar run --agent default --input "hello" --output json
```

## 4. 验收报告落点（H5）

全部命令与测试用例实跑通过后，记录实跑 `TEST-*.xml` 总数、提交哈希与偏差项至 `specs/042-qualityos-slim-rebrand/acceptance-report.md`，并更新 `docs/requirements/qualityos/README.md` 勾选 `Q01`。
