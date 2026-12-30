# QualityOS Q02–Q09 Spec-Kit 执行手册（面向普通模型）

> **本手册用途**：`067` – `074` 全部 8 套 Spec-Kit 规格、设计、数据模型、接口契约与逐文件任务清单已全部就绪。你可以按本手册的顺序，把每一个 Feature 交给更普通的模型按 `tasks.md` 逐项施工；每个 Feature 自带精确文件路径、双轨 Flyway SQL、避坑护栏与 H1–H5 自动化验收门禁。

---

## 1. 全量 Feature 清单与严格执行顺序（DAG 与 Flyway 双重单调）

| 顺序 | PRD | Spec-Kit 目录 | Flyway 双轨迁移 | 前置依赖 | 涉及模块 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | **Q02** | `specs/067-dual-mode-project-isolation/` | **V25** | `066` | core, storage, tool, memory, web(+Vue), cli, boot | ✅ 已验收 (`54a060a1`) |
| 2 | **Q03** | `specs/068-structured-output-contract/` | 无 | `067` | core, provider, web, cli, boot | ✅ 已验收 |
| 3 | **Q04** | `specs/069-multimodal-vision-runtime/` | **V26** | `067` | core, storage, provider, tool, web(+Vue), cli, boot | ✅ 已交付（[验收报告](../specs/069-multimodal-vision-runtime/acceptance-report.md)） |
| 4 | **Q05** | `specs/070-async-long-run-webhook/` | **V27** | `067`（可选 `068`） | core, storage, tool, web, boot | ✅ 已交付（[验收报告](../specs/070-async-long-run-webhook/acceptance-report.md)） |
| 5 | **Q06** | `specs/071-container-sandbox-delegation/` | **V28** | `067` | core, storage, tool, web, boot | ✅ 已交付（[验收报告](../specs/071-container-sandbox-delegation/acceptance-report.md)） |
| 6 | **Q08** | `specs/073-qa-knowledge-rag/` | **V29** | `067` | **增强既有 `qualityos-knowledge`**, core, storage, web | ✅ 已交付（[验收报告](073-qa-knowledge-rag/acceptance-report.md)） |
| 7 | **Q07** | `specs/072-deterministic-qa-workflow/` | **V30** | `068`,`069`,`070`,`071`,`073` | **新增 `qualityos-workflow`**, core, storage, web(+Vue), cli, boot | ✅ 已交付（[验收报告](072-deterministic-qa-workflow/acceptance-report.md)） |
| 8 | **Q09** | `specs/074-qa-eval-mcp-kit/` | **V31** | `068`,`069`,`072` | **新增 `qualityos-eval`**, core, storage, tool, web, cli, boot | ✅ 已交付（[验收报告](074-qa-eval-mcp-kit/acceptance-report.md)） |

> **为什么按此顺序**：
> 按上表严格串行执行 `067(V25) → 068(无) → 069(V26) → 070(V27) → 071(V28) → 073(V29) → 072(V30) → 074(V31)`，既 100% 满足业务 DAG 依赖（Q08 知识库先于 Q07 工作流，Q04 多模态先于 Q07/Q09），又让 Flyway 迁移版本号 `V25 → V26 → V27 → V28 → V29 → V30 → V31` 永远严格递增零乱序冲突（无需开 `outOfOrder`）。

---

## 2. 给普通模型的标准派工提示词模板（直接复制使用）

每次开一个新会话，按下面模板发给普通模型（把 `<NNN-feature-name>` 换成当前要做的目录）：

```text
请严格按照 Spec-Kit 规范执行 `specs/<NNN-feature-name>/` 的实现与验收：

1. 先完整阅读 `AGENTS.md` 以及 `specs/<NNN-feature-name>/` 下的 `spec.md`、`plan.md`、`research.md`、`data-model.md`、`contracts/`、`tasks.md`。
2. 先将 `.specify/feature.json` 指向 `specs/<NNN-feature-name>`，再按 `tasks.md` 的 Phase 顺序逐项实现（不要跳步、不要擅改 `.specify/memory/constitution.md`、不要改历史迁移 `V1–V25`）。
3. 严守 8 条红线：
   - JDK 21 正式语法（禁止 preview API 如 `StructuredTaskScope`）；虚拟线程内禁用 `synchronized` 包裹 DB/HTTP/文件 I/O（改用 `ReentrantLock` / `Semaphore`）；
   - 禁止注册第二个 `TaskDecorator`，跨线程一律走 7 参 `RuntimeContextSnapshot`（或后台轮询线程显式 `ProjectContextHolder.open(...)`）；
   - 禁止启用 Spring AI 自动 tool 执行；`qualityos-core` 零反向依赖其他模块（ArchUnit）；新增模块必须同步写入根 `pom.xml` 的 `<modules>` 与 `<dependencyManagement>` 以及 `ArchitectureTest` 的 `NON_CORE_MODULES` 与 `MODULE_PACKAGES`；
   - PostgreSQL 迁移中所有 `Instant` 时间列必须用 `TIMESTAMPTZ`（SQLite 用 `INTEGER`），禁止用 `BIGINT` 存时间戳；
   - 所有新增 REST 端点必须接入 `AccessAuthorizer` + `ProjectScopeRequestSupport.reconcile`（头体冲突 400）+ 对象级 `DefaultAccessAuthorizer.matchesProjectScope`（跨项目 403）；
   - 禁止用 `toLowerCase(Locale.ROOT)` 触发 SpotBugs `IMPROPER_UNICODE`（ASCII 小写用 char 循环），用户可控字符串进日志前必须用字面量 `.replaceAll("[\r\n]", "_")` 净化；
   - 改动 `qualityos-web/src/main/frontend/` 后必须执行 `npm ci && npm run build` 且保持零 `v-html`（复用 `client.ts` 的 `scopeHeaders()`/`bearerToken()`）；
   - 始终从仓库根目录执行 `mvn -B spotless:apply && mvn -B clean verify`（不要单独跑缺 `-am` 的 `-pl`），测试总数一律从 `qualityos-*/target/**/TEST-*.xml` 汇总（当前 Q01–Q09 全量复审后基线 2,739 项：Surefire 2,724 + Failsafe 15）。
4. 每完成一个 Phase 就跑一次验证；全部完成后在 `specs/<NNN-feature-name>/acceptance-report.md` 填写验收报告，勾选 `tasks.md` 和 `docs/requirements/qualityos/README.md` 对应项。
```

---

## 3. 每个 Feature 必须卡死的 4 个收口动作

1. **全量构建全绿**：`mvn -B spotless:apply && mvn -B clean verify` 退出码 `0`（Failures = 0、Errors = 0）。
2. **双轨迁移已验证**：`sqlite/` 与 `postgresql/` 下对应 `Vxx__*.sql` 均存在且有单元测试回放通过。
3. **Harness 用例全落地**：该 PRD 的 `TC-Qxx-01` ~ `TC-Qxx-06` 全部为真实 JUnit 5 测试方法（禁止手工跳过、禁止空断言）。
4. **验收留证入库**：生成 `specs/<NNN>/acceptance-report.md`，更新 `docs/requirements/qualityos/README.md` 状态为 `[x]`，并提交到 Git。
