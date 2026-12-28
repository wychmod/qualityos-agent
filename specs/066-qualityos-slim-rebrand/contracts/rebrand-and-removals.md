# Contracts: QualityOS 瘦身下线与全线更名契约（Q01）

## 1. 下线接口、工具与后端契约

| 类别 | 下线目标 | 变更后行为（必验断言） |
| --- | --- | --- |
| HTTP 端点 | `GET/POST/PUT/DELETE /api/v1/schedules/**`（`LegacyScheduleApiController`） | 返回 **404 Not Found**；`/api/v2/schedules/**` 与 `/api/v2/agents/{name}/schedules/{key}/run` 保持 200 正常 |
| HTTP 端点 | `/api/v1/team-tasks/**`（`TeamTaskApiController`） | 返回 **404 Not Found**；`/api/v1/sessions/{id}/todos` 保持 200 正常 |
| 内置工具 | `team_task_list` / `team_task_create` / `team_task_claim` / `team_task_update` / `team_task_reconcile`（`TeamTaskTools`） | 不再注册进 `ToolRegistry`，`GET /api/v1/tools` 不可见；`todo_write` / `read_todos` 保持注册可用 |
| 记忆后端 | `memory.backend=mem0`（`Mem0MemoryStore`） | 启动期 fail-fast 抛出 `IllegalArgumentException`，仅接受 `markdown`（默认）与 `sqlite` |
| 顶层资产 | `website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md`、`.github/workflows/pages.yml` | 从当前分支彻底删除（独立官网 `qualityos-docs` 规划至 Phase 5 单独建仓） |

## 2. Maven 坐标与模块映射契约

| 原坐标 / 目录 | 新坐标 / 目录 |
| --- | --- |
| `com.sableos:sableos-parent` | `com.qualityos:qualityos-agent-parent` |
| `sableos-core` | `qualityos-core` |
| `sableos-provider` | `qualityos-provider` |
| `sableos-memory` | `qualityos-memory` |
| `sableos-tool` | `qualityos-tool` |
| `sableos-channel-cli` | `qualityos-channel-cli` |
| `sableos-web` | `qualityos-web` |
| `sableos-storage` | `qualityos-storage` |
| `sableos-cli` | `qualityos-cli` |
| `sableos-boot` | `qualityos-boot` |

## 3. Java 包名、核心类与配置映射契约

| 类别 | 原值 | 新值 |
| --- | --- | --- |
| Java 根包 | `com.sableos.*` | `com.qualityos.*` |
| 启动类 | `com.sableos.boot.SableOsApplication` | `com.qualityos.boot.QualityOsApplication` |
| CLI 主类与命令名 | `com.sableos.cli.SableOsCli`（`sableos`） | `com.qualityos.cli.QualityOsCli`（`qos-agent`） |
| 运行时装配类 | `com.sableos.cli.SableOsRuntime` | `com.qualityos.cli.QualityOsRuntime` |
| 工具接口 | `com.sableos.core.tool.SableTool` | `com.qualityos.core.tool.QualityTool` |
| 配置属性前缀 | `sableos.*` | `qualityos.*` |
| 环境变量前缀 | `SABLEOS_*`（15 项全量切换） | `QUALITYOS_*` |
| 默认工作区与库文件 | `.sableos` / `sableos.db` | `.qualityos` / `qualityos.db` |
| 钩子跳过变量 | `SKIP_SABLEOS_HOOKS` | `SKIP_QUALITYOS_HOOKS` |
| `spring.application.name` | `sableos` | `qualityos-agent` |

## 4. Vue 调试台品牌契约

- 路由挂载基路径 `/admin/` 与后端 API `/api/v1/**`、`/api/v2/schedules/**` 保持零破坏兼容。
- 页面 `<title>`、侧栏主品牌名称、中英文 i18n 文案与 `package.json` name 统一为 `QualityOS` / `qualityos-admin`。
- 构建产物必须由 `npm ci && npm run build` 写入 `qualityos-web/src/main/resources/static/admin/**` 并随仓库提交。

## 5. 零残留静态扫描契约（H1）

排除 `target/`、`node_modules/`、`specs/`、`docs/reports/`、`docs/class copy/`、`static/admin/`、`.agents/`、`.git/`、`.specify/memory/constitution.md` 后，以下正则在 `.java,.xml,.yaml,.yml,.ts,.vue,.json,.properties,.html,.sh` 文件中命中数必须为 **0**：

```text
com\.sableos|sableos\.|sableos-|SABLEOS_
```
