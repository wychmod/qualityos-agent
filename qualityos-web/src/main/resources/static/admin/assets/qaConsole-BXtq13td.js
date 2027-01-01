const c=[{value:"",label:"自由文本（不约束 Schema）"},{value:"qa.test_plan.v1",label:"qa.test_plan.v1 — 测试计划"},{value:"qa.test_cases.v1",label:"qa.test_cases.v1 — 测试用例集"},{value:"qa.failure_triage.v1",label:"qa.failure_triage.v1 — 失败归因"},{value:"qa.quality_gate.v1",label:"qa.quality_gate.v1 — 质量门禁裁决"},{value:"eval.judge_score.v1",label:"eval.judge_score.v1 — 裁判评分"}],l=["PRD_MARKDOWN","OPENAPI_SPEC","SQL_DDL","DEFECT_HISTORY","CODE_SUMMARY","GENERIC"],n=["case","design","git","ui","api","data","precision","perf","chaos","sec","obs","metrics","env","report"],s=new Set(n),o=/(token|secret|key|auth|cookie|password|credential)/i,i={forbiddenToolCount:"存在禁用工具调用违规（红线拦截）",passRateDrop:"通过率较基线下降超过 3%",avgTokenIncrease:"平均 Token 消耗较基线上升超过 30%"};function d(t){return i[t]??t}function _(t,e){if(e===null||Number.isNaN(e))return"";const a=(t-e)*100;return`${a>=0?"+":""}${a.toFixed(1)}%`}function m(t,e){if(e===null||e<=0||Number.isNaN(e))return"";const a=(t-e)/e*100;return`${a>=0?"+":""}${a.toFixed(1)}%`}function p(t){const e=t.indexOf(".");if(e<=0)return null;const a=t.slice(0,e).toLowerCase();return s.has(a)?a:null}function E(t,e){const a=e.trim();return a.startsWith("env:")||a.startsWith("config:")||o.test(t)?"••••••":a.length>48?`${a.slice(0,48)}…`:a}function N(t){const e=t.trim().toLowerCase();return e.endsWith(".sql")||e.includes("ddl")?"SQL_DDL":e.includes("openapi")||e.includes("swagger")||e.endsWith(".yaml")||e.endsWith(".yml")?"OPENAPI_SPEC":e.includes("bug")||e.includes("defect")||e.includes("incident")?"DEFECT_HISTORY":e.endsWith(".md")||e.endsWith(".markdown")?"PRD_MARKDOWN":"GENERIC"}function f(t){const e=t.trim();if(e.length===0)return{ok:!0,error:""};try{const a=JSON.parse(e);return typeof a!="object"||a===null||Array.isArray(a)?{ok:!1,error:'必须是 JSON 对象（例如 {"buildId":"ci-101"}）'}:{ok:!0,error:""}}catch(a){return{ok:!1,error:a instanceof Error?`JSON 解析失败：${a.message}`:"JSON 格式非法"}}}function g(t){return t==="PENDING"||t==="RUNNING"}function S(t){return t==="FAILED"||t==="CANCELLED"||t==="TIMED_OUT"||t==="BUDGET_EXCEEDED"}const u={"CI-Failure-Triage":`{
  "buildId": "ci-demo-2027-01"
}`,"UI-Explore-Gen":`{
  "targetUrl": "https://example.com"
}`,"PR-CaseGen":`{
  "prNumber": "42"
}`,"PR-TestGen":"{}","Auto-Heal":"{}","Release-Risk-Gate":"{}"};function A(t){return u[t]??"{}"}const T={"CI-Failure-Triage":`name: CI-Failure-Triage-Custom
version: 1
entryNode: triage
nodes:
  - id: triage
    type: AGENT_NODE
    agentName: qa-tester
    outputSchema: qa.failure_triage.v1
    promptTemplate: "归因构建 {{vars.buildId}}"`,"Release-Risk-Gate":`name: Release-Risk-Gate-Custom
version: 1
entryNode: fanout
nodes:
  - id: fanout
    type: PARALLEL_BRANCH_NODE
    branches: [branch_product, branch_test]
    maxParallelBranches: 2
  - id: branch_product
    type: AGENT_NODE
    agentName: qa-gate
    outputSchema: qa.quality_gate.v1
    promptTemplate: "评估产品变更风险"
  - id: branch_test
    type: AGENT_NODE
    agentName: qa-gate
    outputSchema: qa.quality_gate.v1
    promptTemplate: "评估测试回归风险"
  - id: release
    type: AGENT_NODE
    agentName: qa-gate
    outputSchema: qa.quality_gate.v1
    promptTemplate: "汇总发布风险门禁"
edges:
  - from: fanout
    to: release`,"PR-CaseGen":`name: PR-CaseGen-Custom
version: 1
entryNode: author_cases
nodes:
  - id: author_cases
    type: AGENT_NODE
    agentName: qa-case-author
    outputSchema: qa.test_cases.v1
    promptTemplate: "根据变更生成测试用例：{{vars.summary}}"`},v=JSON.stringify({name:"login-golden-set",version:"1.0",taskType:"TEST_CASE_GEN",description:"登录验证码风控边界黄金评测集",cases:[{caseKey:"login-lockout-5x",prompt:"用户手机号+验证码登录，验证码 5 分钟过期、连续输错 5 次锁定 15 分钟。请输出符合 qa.test_cases.v1 的测试用例。",expectedSchema:"qa.test_cases.v1",requiredTools:[],forbiddenTools:["send_notify"],expectedKeywords:["15","验证码"],rubricJson:'{"criteria":[{"name":"boundary_coverage","weight":0.6},{"name":"clarity","weight":0.4}]}'}]},null,2);export{T as B,c as Q,v as S,l as a,g as b,S as c,p as d,m as e,_ as f,N as i,E as m,A as p,d as t,f as v};
