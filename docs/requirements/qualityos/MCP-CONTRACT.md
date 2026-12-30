# QualityOS 14 域 QA MCP 契约

本文件是 `qos-agent mcp verify` 的权威规则。校验器是 `McpContractHarness`。配置模板使用 `McpConfigLoader` 认识的键：顶层 `servers` 列表，以及每条里的 `name`、`transport`、`command`、`env`、`url`、`credential_ref`、`auth_header`、`auth_scheme`、`enabled`、`connect_timeout_ms`、`read_timeout_ms`、`project_id`、`target_env`。不认识的键会被忽略，可以用来写适配说明。

## 1. 域

工具名必须匹配：

`^(case|design|git|ui|api|data|precision|perf|chaos|sec|obs|metrics|env|report)\.[a-z][a-z0-9_]*$`

| 域 | 职责 | 具名工具 |
| --- | --- | --- |
| case | QualityOS Hub 用例 | `case.search_cases`、`case.get_case`、`case.create_draft_cases`、`case.link_execution_result` |
| design | 需求与设计产物 | `design.parse_prd`、`design.verify_artifacts` |
| git | GitHub 官方 MCP 或 CODING OpenAPI 薄适配 | `git.get_mr_diff`、`git.get_file`、`git.get_linked_issue`、`git.create_mr` |
| ui | 浏览器探索 | 例如 `ui.capture_screenshot` |
| api | 接口探测 | 域内蛇形动作 |
| data | 数据准备 | 域内蛇形动作 |
| precision | 变更影响 | `precision.analyze_diff_impact`、`precision.find_uncovered_changes` |
| perf | 性能 | `perf.run_k6`、`perf.query_bottleneck` |
| chaos | 故障注入 | 域内蛇形动作 |
| sec | 安全检查 | 域内蛇形动作 |
| obs | 可观测性 | 域内蛇形动作 |
| metrics | 质量指标 | `metrics.query_quality_kpi`、`metrics.get_flaky_topn`、`metrics.get_ai_roi` |
| env | 环境健康 | `env.check_health` |
| report | 报告 | 域内蛇形动作 |

动作段是小写蛇形，形如 `verb_noun`。大小写混用、缺少点号、或使用这 14 个域以外的前缀，都记 `TOOL_NAME`。

## 2. 输入 Schema

`inputSchema` 必须能解析成 JSON，且根上 `type` 为 `object`。缺 Schema 或根类型不是 object，记 `INPUT_SCHEMA`。

大日志、大 diff 用分页游标、截断上限或产物引用，不把整段正文塞进一次响应。

## 3. 注解

`readOnlyHint`、`destructiveHint`、`idempotentHint` 三个布尔值都必须显式出现。缺任何一个记 `ANNOTATIONS`。未注解的工具在 `RunMode.EVAL` 里按会改变状态处理，并被 `[DENIED:EVAL]` 拒绝。

运行时不信任远端注解：`McpToolAdapter.executionAttributes()` 对所有远端 MCP 工具一律返回 `DEFAULT_UNKNOWN`（串行、不可并行），`readOnlyHint` / `destructiveHint` 只用于本契约文档校验（`mcp verify`），**不作为并行放行或 `EVAL` 放行依据**；`EVAL` 下远端 MCP 工具默认被 `[DENIED:EVAL]` 拒绝。`McpConfigLoader` 只支持文档列出的键，不支持自定义 `headers` / `scopes`；stdio `env` 值支持 `env:` / `config:` 引用并在连接前解析，stdio 不使用 HTTP 认证头。

## 4. 错误码

若工具声明 `errorCode` 枚举，每个值必须是：

`INVALID_PARAM`、`AUTH_DENIED`、`ENV_UNAVAILABLE`、`TARGET_TIMEOUT`、`BUSINESS_ASSERTION_FAILED`。

其它值记 `ERROR_CODE`。响应里给结构化 `errorCode`，不回原始堆栈。

## 5. 图片

`ImageContent` 只允许 `image/png`、`image/jpeg`、`image/webp`。其它 MIME 记 `IMAGE_MIME`。Q04 消费的是图片内容，不是一条浏览器实况管线。

## 6. 凭据

`credential_ref` 非空时必须以 `env:` 或 `config:` 开头。名字里带 `token`、`secret`、`password`、`credential`、`api_key`、`apikey` 的环境变量，值也必须是这两种引用。明文记 `CREDENTIAL`。比较时只折叠 ASCII 大写，不使用区域设置转换。

## 7. 退出码

`qos-agent mcp verify --server <name> [--project <p>] [--env <e>] --output json`

| 码 | 含义 |
| --- | --- |
| 0 | PASS，违规列表为空 |
| 1 | FAIL，`violations[]` 含 `ruleId`、`toolName`、`message`、`remediation` |
| 2 | INPUT_ERROR，缺少或未知 `--server`，或标志不合法 |
| 3 | CONNECT_ERROR，服务未连接或握手失败 |

模板见 `examples/mcp-templates/playwright-mcp.yaml` 与 `examples/mcp-templates/github-readonly-mcp.yaml`。
