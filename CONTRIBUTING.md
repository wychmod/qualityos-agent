# 参与贡献

QualityOS（`qualityos-agent`）用 Issue 和 Pull Request 协作。先读 [AGENTS.md](AGENTS.md)，测开演进需求见 [docs/requirements/qualityos/README.md](docs/requirements/qualityos/README.md)，底层架构以 [技术方案](docs/TechnicalSolution.md) 为准。

## 环境

- JDK 21
- Maven 3.9+
- 改调试台时另需 Node.js。前端构建不在 Maven 里，改完 `qualityos-web/src/main/frontend` 后要执行 `npm ci && npm run build`，再提交 `qualityos-web/src/main/resources/static/admin/`

## 改代码

1. 从 `main` 拉最新，按功能规格开分支。
2. 新功能与改动遵循 Spec-Kit 流程，先更新 `specs/<feature>/` 里的 `spec.md`、`plan.md` 和 `tasks.md`，再改代码。
3. 不要由 AI 擅改 `.specify/memory/constitution.md`。
4. 提交前在仓库根目录执行 `mvn spotless:apply`，再执行 `mvn -B clean verify`。本地默认跳过 OWASP 依赖扫描，CI 会单独跑。
5. 需要真实模型或外部 PostgreSQL 实例的集成测试默认按标签/条件跳过；配置相应环境变量后再单独执行。

## 模块与文档

当前包含 11 个 `qualityos-*` 模块（含 `qualityos-persona` 人格库与 `qualityos-knowledge` 本地知识库，双轨 Flyway 迁移至 V24）。后续 Q02–Q09 测开模块演进以 `docs/requirements/qualityos/README.md` 为准；`docs/reports/` 默认不入库。

## Pull Request

PR 指向 `main`，说明改动内容、关联规格与本地验证结果（包含 `mvn -B clean verify` 及必要时的 `examples/quickstart/verify.py` 结果）。
