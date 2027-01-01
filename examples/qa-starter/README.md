# QualityOS 测开引擎实机测试启动包（`examples/qa-starter`）

本目录提供一套**开箱即用的测开 Agent 角色组与配置模板**，覆盖全部 6 条内置工作流引用的角色（`qa-tester`、`qa-planner`、`qa-case-author`、`qa-generator`、`qa-healer`、`qa-gate`、`qa-judge`），方便直接上手实测。

---

## 1. 准备测试工作目录（30 秒）

假设仓库根目录已跑完 `mvn -B clean verify` 产出 `qualityos-boot/target/qualityos-boot-0.2.0.jar`：

```powershell
# 创建干净的试跑目录，避免污染源码仓
New-Item -ItemType Directory -Force D:\qualityos-playground\.qualityos | Out-Null
Copy-Item qualityos-boot\target\qualityos-boot-0.2.0.jar D:\qualityos-playground\
Copy-Item examples\qa-starter\application.yaml D:\qualityos-playground\
Copy-Item -Recurse examples\qa-starter\agents D:\qualityos-playground\.qualityos\agents
Set-Location D:\qualityos-playground
```

### 离线零成本冒烟（无需 API Key）
```powershell
py -3 D:\idea\sableos\examples\quickstart\verify.py qualityos-boot-0.2.0.jar
```

### 配置真实大模型（OpenAI 兼容 / DeepSeek / 通义千问 / Gemini 网关）
```powershell
$env:MODEL_BASE_URL = "https://your-openai-compatible-endpoint/v1"
$env:MODEL_API_KEY  = "sk-your-key"
# 如需切换具体模型名，修改 .qualityos\agents\*\AGENT.md 里的 provider.model
```

---

## 2. 按顺序实测 7 大测开核心能力

### 测试 1：单次结构化输出（Q03 JSON Schema 强约束）
```powershell
java -jar qualityos-boot-0.2.0.jar run `
  -a qa-case-author `
  -m "用户登录接口：手机号+验证码登录，验证码 5 分钟过期、连续输错 5 次锁定 15 分钟。请输出完整测试用例集。" `
  --schema qa.test_cases.v1 `
  --project demo --env fat `
  --output json
```
预期：退出码 `0`，stdout 为纯 JSON 且 `structuredOutput` 严格通过 `qa.test_cases.v1` 校验。

### 测试 2：多模态视觉截图理解（Q04 Vision）
```powershell
java -jar qualityos-boot-0.2.0.jar run `
  -a qa-tester `
  -m "分析这张页面截图是否存在布局错乱或报错提示，给出测试关注点" `
  --image .\screenshot.png `
  --project demo --env fat `
  --output json
```
*(若模型不支持视觉，前置门禁会直接拦截并 0 次调用上游。)*

### 测试 3：启动服务 + Vue 3 调试控制台（含工作流视图 & 传图对话）
```powershell
$env:QUALITYOS_SECURITY_TOKENS_0_ID    = "local"
$env:QUALITYOS_SECURITY_TOKENS_0_TOKEN = "local-dev-token-123456"
java -jar qualityos-boot-0.2.0.jar serve
```
1. 浏览器打开调试台：`http://127.0.0.1:8080/admin/`，填入令牌 `local-dev-token-123456`；
2. 打开 OpenAPI / Swagger 调试所有 REST 端点：`http://127.0.0.1:8080/swagger-ui.html`；
3. 在「会话」页切到 `qa-tester` 拖拽上传截图测试多模态对话；在「工作流」页查看工作流运行状态；在「审计查询」页核对 `llm_calls` / `tool_invocations` / `traceId`。

### 测试 4：测开知识库导入与混合检索（Q08）
```powershell
$headers = @{
  "Authorization" = "Bearer local-dev-token-123456"
  "X-QualityOS-Project" = "demo"
  "X-QualityOS-Env" = "fat"
  "Content-Type" = "application/json"
}
$doc = @{
  sourceKey = "prd/login-rules.md"
  docType   = "PRD_MARKDOWN"
  version   = "1.0"
  tags      = @("auth", "login")
  content   = "# 登录规则`n## 错误码`nERR_AUTH_4012: 验证码连续错误 5 次锁定 15 分钟。"
} | ConvertTo-Json -Depth 5

Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8080/api/v1/knowledge/documents" -Headers $headers -Body $doc
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8080/api/v1/knowledge/search" -Headers $headers -Body '{"query":"ERR_AUTH_4012","topK":3}'
```

### 测试 5：长耗时异步运行 + 幂等受理 + Webhook 回调（Q05）
```powershell
$asyncHeaders = $headers.Clone()
$asyncHeaders["Idempotency-Key"] = "qa-demo-run-001"
$body = @{
  profile        = "qa-case-author"
  message        = "生成退款边界测试用例"
  timeoutSeconds = 300
  maxIterations  = 15
  outputSchema   = @{ name = "qa.test_cases.v1" }
} | ConvertTo-Json -Depth 5
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8080/api/v1/runs/async" -Headers $asyncHeaders -Body $body
```
*(若附加 `callbackUrl`，需先在「沙箱白名单」放行回调域名，终态回调载荷自动包含真实聚合的 `usage.promptTokens` / `usage.completionTokens`。)*

### 测试 6：确定性工作流与持久化评测 + LLM 裁判（Q07 & Q09）
```powershell
# 查看已注册的 6 条内置工作流
Invoke-RestMethod -Uri "http://127.0.0.1:8080/api/v1/workflows" -Headers $headers

# 导入评测集并启用 qa-judge 语义裁判跑分
$ds = @{
  name = "login-golden-set"
  version = "1.0"
  taskType = "TEST_CASE_GEN"
  cases = @(
    @{
      caseKey = "login-lockout"
      prompt = "为手机号验证码登录（错误5次锁定15分钟）生成测试用例"
      expectedSchema = "qa.test_cases.v1"
      rubricJson = '{"criteria":[{"name":"boundary_coverage","weight":1.0}]}'
    }
  )
} | ConvertTo-Json -Depth 6
$created = Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8080/api/v1/eval/datasets" -Headers $headers -Body $ds
$evalBody = @{
  datasetId = $created.data.datasetId
  targetType = "AGENT"
  targetName = "qa-case-author"
  judgeProfile = "qa-judge"
} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8080/api/v1/eval/runs" -Headers $headers -Body $evalBody
```

### 测试 7：接入远端 MCP（含 `X-MCP-Readonly` 自定义头）并跑契约校验（Q09）
1. 将 `examples/mcp-templates/github-readonly-mcp.yaml` 或 `playwright-mcp.yaml` 复制为 `.qualityos/mcp_servers.yaml`；
2. 设置 `$env:GITHUB_TOKEN = "github_pat_..."`（并将 `api.githubcopilot.com` 加入沙箱 HTTP 白名单）；
3. 运行契约自检：
```powershell
java -jar qualityos-boot-0.2.0.jar mcp verify --server github-readonly --output json
```
