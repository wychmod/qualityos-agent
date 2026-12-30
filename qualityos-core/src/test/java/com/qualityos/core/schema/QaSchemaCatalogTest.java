package com.qualityos.core.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * TC-Q03-05：四套内置测开 Schema 的契约自检（正样本必过、缺字段 / 错枚举必拒）。
 *
 * <p>同时覆盖 TC-Q03-04 的核心单元断言：语法损坏的 JSON Schema、未知内置名、外部 {@code $ref}、超 64 KiB、越界纠偏次数都在 {@link
 * OutputSchemaSpec} 构造期被拒，绝不留到运行期——这正是「零模型调用」的前置条件。
 */
class QaSchemaCatalogTest {

  private static final QaSchemaCatalog CATALOG = new QaSchemaCatalog();
  private static final StructuredOutputValidator VALIDATOR = StructuredOutputValidator.shared();

  // ---------- TC-Q03-05：四套内置 Schema 的正负样本 ----------

  @Nested
  @DisplayName("TC-Q03-05 内置 Schema 契约自检")
  class BuiltInSchemaContract {

    @Test
    @DisplayName("四套内置名全部可解析且 catalog 与 spec 名一致")
    void allBuiltInsResolve() {
      assertThat(CATALOG.names())
          .containsExactly(
              "qa.test_plan.v1",
              "qa.test_cases.v1",
              "qa.failure_triage.v1",
              "qa.quality_gate.v1",
              "eval.judge_score.v1");
      for (String name : CATALOG.names()) {
        OutputSchemaSpec spec = CATALOG.resolve(name);
        assertThat(spec.name()).isEqualTo(name);
        assertThat(spec.schemaVersion()).isEqualTo("v1");
        assertThat(spec.maxRepairAttempts())
            .isEqualTo(OutputSchemaSpec.DEFAULT_MAX_REPAIR_ATTEMPTS);
        assertThat(spec.strict()).isFalse();
        assertThat(CATALOG.isBuiltIn(name)).isTrue();
      }
    }

    @Test
    @DisplayName("qa.test_plan.v1：正样本通过，缺 scope / 错 testType 被拒且带精确路径")
    void testPlanPositiveAndNegative() {
      OutputSchemaSpec spec = CATALOG.resolve("qa.test_plan.v1");
      String positive =
          """
          {"title":"登录回归","scope":["登录","登出"],
           "risks":[{"id":"R1","severity":"P0","description":"鉴权失败","mitigation":"双人复核"}],
           "preconditions":["测试库已初始化"],
           "scenarios":[{"id":"S1","title":"正确密码","priority":"P0","testType":"API","objective":"校验 200"}]}
          """;
      assertThat(VALIDATOR.validate(spec, positive).valid()).isTrue();

      String missingScope =
          """
          {"title":"t","risks":[],"preconditions":[],"scenarios":[
            {"id":"S1","title":"t","priority":"P1","testType":"UNIT","objective":"o"}]}
          """;
      assertRejected(spec, missingScope, "$", "scope");

      String badTestType =
          """
          {"title":"t","scope":["a"],"risks":[],"preconditions":[],"scenarios":[
            {"id":"S1","title":"t","priority":"P1","testType":"SMOKE","objective":"o"}]}
          """;
      assertRejected(spec, badTestType, "$.scenarios[0].testType", null);

      String nonEmptyScopeRequired =
          """
          {"title":"t","scope":[],"risks":[],"preconditions":[],"scenarios":[
            {"id":"S1","title":"t","priority":"P1","testType":"UNIT","objective":"o"}]}
          """;
      assertRejected(spec, nonEmptyScopeRequired, "$.scope", null);
    }

    @Test
    @DisplayName("qa.test_cases.v1：正样本通过，缺 steps / stepNo<1 被拒")
    void testCasesPositiveAndNegative() {
      OutputSchemaSpec spec = CATALOG.resolve("qa.test_cases.v1");
      String positive =
          """
          {"suiteName":"下单冒烟","cases":[{"id":"C1","title":"下单成功","priority":"P0",
            "preconditions":["库存充足"],"steps":[{"stepNo":1,"action":"提交订单","expectedAssertion":"订单号非空"}],
            "tags":["smoke"]}]}
          """;
      assertThat(VALIDATOR.validate(spec, positive).valid()).isTrue();

      String missingSteps =
          """
          {"suiteName":"s","cases":[{"id":"C1","title":"t","priority":"P0","preconditions":[],"tags":[]}]}
          """;
      assertRejected(spec, missingSteps, "$.cases[0]", "steps");

      String stepNoZero =
          """
          {"suiteName":"s","cases":[{"id":"C1","title":"t","priority":"P0","preconditions":[],
            "steps":[{"stepNo":0,"action":"a","expectedAssertion":"e"}],"tags":[]}]}
          """;
      assertRejected(spec, stepNoZero, "$.cases[0].steps[0].stepNo", null);
    }

    @Test
    @DisplayName("qa.failure_triage.v1：正样本通过，缺 category / 置信度越界被拒")
    void failureTriagePositiveAndNegative() {
      OutputSchemaSpec spec = CATALOG.resolve("qa.failure_triage.v1");
      String positive =
          """
          {"category":"ENV_FLAKY","confidence":0.82,"summary":"测试环境 DNS 抖动",
           "rootCauseEvidence":[{"source":"job-log","excerpt":"Temporary failure in name resolution"}],
           "recommendedAction":"RERUN_JOB"}
          """;
      assertThat(VALIDATOR.validate(spec, positive).valid()).isTrue();

      String missingCategory =
          """
          {"confidence":0.5,"summary":"s","rootCauseEvidence":[{"source":"x","excerpt":"y"}],
           "recommendedAction":"CREATE_BUG"}
          """;
      assertRejected(spec, missingCategory, "$", "category");

      String badEnum =
          """
          {"category":"SCRIPT_BUG","confidence":0.5,"summary":"s",
           "rootCauseEvidence":[{"source":"x","excerpt":"y"}],"recommendedAction":"CREATE_BUG"}
          """;
      assertRejected(spec, badEnum, "$.category", null);

      String confidenceTooHigh =
          """
          {"category":"PRODUCT_BUG","confidence":1.4,"summary":"s",
           "rootCauseEvidence":[{"source":"x","excerpt":"y"}],"recommendedAction":"CREATE_BUG"}
          """;
      assertRejected(spec, confidenceTooHigh, "$.confidence", null);

      String emptyEvidence =
          """
          {"category":"PRODUCT_BUG","confidence":0.4,"summary":"s","rootCauseEvidence":[],
           "recommendedAction":"CREATE_BUG"}
          """;
      assertRejected(spec, emptyEvidence, "$.rootCauseEvidence", null);
    }

    @Test
    @DisplayName("qa.quality_gate.v1：正样本通过，错 verdict / 缺 blockers 被拒")
    void qualityGatePositiveAndNegative() {
      OutputSchemaSpec spec = CATALOG.resolve("qa.quality_gate.v1");
      String positive =
          """
          {"verdict":"BLOCK","summary":"阻断发布",
           "blockers":[{"id":"B1","severity":"CRITICAL","message":"支付回归失败","evidenceRef":"job-42"}],
           "metrics":{"passRate":0.91,"lineCoverage":0.77,"failedCount":3},
           "evidenceRefs":["job-42","report-7"]}
          """;
      assertThat(VALIDATOR.validate(spec, positive).valid()).isTrue();

      String badVerdict =
          """
          {"verdict":"GO","summary":"s","blockers":[],"metrics":{},"evidenceRefs":[]}
          """;
      assertRejected(spec, badVerdict, "$.verdict", null);

      String missingBlockers =
          """
          {"verdict":"PASS","summary":"s","metrics":{},"evidenceRefs":[]}
          """;
      assertRejected(spec, missingBlockers, "$", "blockers");

      String badSeverity =
          """
          {"verdict":"WARN","summary":"s",
           "blockers":[{"id":"B1","severity":"SEVERE","message":"m","evidenceRef":"r"}],
           "metrics":{},"evidenceRefs":[]}
          """;
      assertRejected(spec, badSeverity, "$.blockers[0].severity", null);

      String extraRootProperty =
          """
          {"verdict":"PASS","summary":"s","blockers":[],"metrics":{},"evidenceRefs":[],"approvedBy":"me"}
          """;
      assertRejected(spec, extraRootProperty, "$", "approvedBy");
    }

    @Test
    @DisplayName("四套内置 Schema 的 $schema 都是 Draft 2020-12 且体积远低于上限")
    void builtInsDeclareDraft202012() {
      for (String name : CATALOG.names()) {
        String schema = CATALOG.builtInSchema(name);
        assertThat(schema).contains("https://json-schema.org/draft/2020-12/schema");
        assertThat(schema.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
            .isLessThan(StructuredOutputValidator.MAX_SCHEMA_BYTES);
        // 构造期已经过元 Schema 校验；这里再显式跑一次，证明「内置即合规」不是靠缓存蒙对的。
        assertThatCode(() -> VALIDATOR.verifySchema(name, schema)).doesNotThrowAnyException();
      }
    }
  }

  // ---------- TC-Q03-04：非法入参 Schema 的前置拒绝（单元层） ----------

  @Nested
  @DisplayName("TC-Q03-04 非法 Schema 前置拒绝")
  class InvalidSchemaRejection {

    @Test
    @DisplayName("未知内置名且无内联 Schema：构造 spec 即失败并列举可选名")
    void unknownBuiltInNameRejected() {
      assertThatThrownBy(() -> CATALOG.resolve("qa.unknown.v9", null, false, 2))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("未知的内置 Schema 名")
          .hasMessageContaining("qa.quality_gate.v1");
    }

    @Test
    @DisplayName("语法损坏的 JSON Schema 被拒")
    void brokenJsonSchemaRejected() {
      assertThatThrownBy(() -> CATALOG.resolve("custom", "{\"type\": ", false, 2))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("不是合法 JSON");
    }

    @Test
    @DisplayName("非法关键字（type 为整数）未过 Draft 2020-12 元 Schema 校验")
    void invalidKeywordRejected() {
      assertThatThrownBy(() -> CATALOG.resolve("custom", "{\"type\": 12345}", false, 2))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("JSON Schema");
    }

    @Test
    @DisplayName("外部 $ref（http / https / file）在构造期即被阻断")
    void externalRefRejected() {
      for (String ref :
          List.of(
              "https://evil.example/x.json", "http://evil.example/x.json", "file:///etc/passwd")) {
        String schema = "{\"type\":\"object\",\"properties\":{\"a\":{\"$ref\":\"" + ref + "\"}}}";
        assertThatThrownBy(() -> CATALOG.resolve("custom", schema, false, 2))
            .as("ref=%s", ref)
            .isInstanceOf(InvalidSchemaException.class)
            .hasMessageContaining("禁止外部引用");
      }
    }

    @Test
    @DisplayName("文档内 #/$defs/... 引用被允许")
    void localRefAllowed() {
      String schema =
          """
          {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
           "required":["category"],
           "properties":{"category":{"$ref":"#/$defs/cat"}},
           "$defs":{"cat":{"enum":["A","B"]}}}
          """;
      OutputSchemaSpec spec = CATALOG.resolve("custom", schema, false, 2);
      assertThat(VALIDATOR.validate(spec, "{\"category\":\"A\"}").valid()).isTrue();
      assertThat(VALIDATOR.validate(spec, "{\"category\":\"C\"}").valid()).isFalse();
    }

    @Test
    @DisplayName("属性名恰好是 $ref 或数据关键字里出现 $ref 字符串时不被误判为外部引用")
    void refLikePropertyNameAndDataAreAllowed() {
      String schema =
          """
          {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
           "properties":{"$ref":{"type":"string"},"template":{"const":{"$ref":"https://example.invalid/doc"}}}}
          """;
      OutputSchemaSpec spec = CATALOG.resolve("custom", schema, false, 2);
      assertThat(VALIDATOR.validate(spec, "{\"$ref\":\"#/local\"}").valid()).isTrue();
    }

    @Test
    @DisplayName("超过 64 KiB 的 Schema 被拒")
    void oversizedSchemaRejected() {
      String filler = "x".repeat(StructuredOutputValidator.MAX_SCHEMA_BYTES);
      String schema = "{\"type\":\"object\",\"description\":\"" + filler + "\"}";
      assertThatThrownBy(() -> CATALOG.resolve("custom", schema, false, 2))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("超过");
    }

    @Test
    @DisplayName("非 Draft 2020-12 方言被拒（$schema 白名单）")
    void wrongDialectRejected() {
      String schema =
          "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\"}";
      assertThatThrownBy(() -> CATALOG.resolve("custom", schema, false, 2))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("Draft 2020-12");
    }

    @Test
    @DisplayName("纠偏次数越界（-1 / 4）被拒")
    void repairAttemptsOutOfRangeRejected() {
      String schema = "{\"type\":\"object\"}";
      assertThatThrownBy(() -> CATALOG.resolve("custom", schema, false, -1))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("maxRepairAttempts");
      assertThatThrownBy(() -> CATALOG.resolve("custom", schema, false, 4))
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("maxRepairAttempts");
      assertThatCode(() -> CATALOG.resolve("custom", schema, false, 0)).doesNotThrowAnyException();
      assertThatCode(() -> CATALOG.resolve("custom", schema, false, 3)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("非法 Schema 名（空 / 含空格 / 超长）被拒")
    void invalidSpecNameRejected() {
      String schema = "{\"type\":\"object\"}";
      assertThatThrownBy(() -> new OutputSchemaSpec("has space", schema))
          .isInstanceOf(InvalidSchemaException.class);
      assertThatThrownBy(() -> new OutputSchemaSpec("a".repeat(129), schema))
          .isInstanceOf(InvalidSchemaException.class);
      assertThatThrownBy(() -> new OutputSchemaSpec(null, schema))
          .isInstanceOf(InvalidSchemaException.class);
    }

    @Test
    @DisplayName("非法 Schema 名的错误消息已净化换行并截断超长输入")
    void invalidSpecNameMessageIsSanitizedAndBounded() {
      String schema = "{\"type\":\"object\"}";
      String badName = "bad\nname\r" + "x".repeat(500);
      assertThatThrownBy(() -> new OutputSchemaSpec(badName, schema))
          .isInstanceOfSatisfying(
              InvalidSchemaException.class,
              invalid -> {
                assertThat(invalid.getMessage()).doesNotContain("\n").doesNotContain("\r");
                assertThat(invalid.getMessage().length()).isLessThan(300);
                assertThat(invalid.getMessage()).contains("bad_name_");
              });
    }
  }

  // ---------- 围栏与 strict 语义（Edge Cases） ----------

  @Nested
  @DisplayName("Markdown 围栏处理")
  class FenceHandling {

    private final OutputSchemaSpec nonStrict = CATALOG.resolve("qa.quality_gate.v1");
    private final OutputSchemaSpec strict = CATALOG.resolve("qa.quality_gate.v1").withStrict(true);

    private static final String VALID_GATE =
        """
        {"verdict":"PASS","summary":"ok","blockers":[],"metrics":{},"evidenceRefs":[]}
        """;

    @Test
    @DisplayName("非 strict：剥掉一层 ```json 围栏后通过，并标记 strippedFence")
    void nonStrictUnwrapsSingleFence() {
      StructuredOutputValidationResult result =
          VALIDATOR.validate(nonStrict, "```json\n" + VALID_GATE.strip() + "\n```");
      assertThat(result.valid()).isTrue();
      assertThat(result.strippedFence()).isTrue();
      assertThat(result.parsedJson().path("verdict").asText()).isEqualTo("PASS");
    }

    @Test
    @DisplayName("strict：围栏一律按非法处理，纠偏消息说明只接受裸 JSON")
    void strictRejectsFence() {
      StructuredOutputValidationResult result =
          VALIDATOR.validate(strict, "```json\n" + VALID_GATE.strip() + "\n```");
      assertThat(result.valid()).isFalse();
      assertThat(result.strippedFence()).isFalse();
      assertThat(result.errors().get(0)).contains("strict");
    }

    @Test
    @DisplayName("多个围栏块 / 围栏后仍有内容：不剥离，按非法 JSON 处理")
    void multipleFencesNotUnwrapped() {
      String twoBlocks = "```json\n{\"a\":1}\n```\n\n```json\n{\"b\":2}\n```";
      StructuredOutputValidationResult result = VALIDATOR.validate(nonStrict, twoBlocks);
      assertThat(result.valid()).isFalse();
      assertThat(result.strippedFence()).isFalse();

      String trailingProse = "```json\n" + VALID_GATE.strip() + "\n```\n以上是结果";
      assertThat(VALIDATOR.validate(nonStrict, trailingProse).valid()).isFalse();
    }

    @Test
    @DisplayName("非 JSON 语言标记的围栏不被剥离")
    void nonJsonFenceNotUnwrapped() {
      StructuredOutputValidationResult result =
          VALIDATOR.validate(nonStrict, "```text\n" + VALID_GATE.strip() + "\n```");
      assertThat(result.valid()).isFalse();
      assertThat(result.strippedFence()).isFalse();
    }

    @Test
    @DisplayName("空输出 / 非 JSON 文本给出可读错误路径")
    void emptyAndGarbageRejected() {
      assertThat(VALIDATOR.validate(nonStrict, "   ").errors().get(0)).contains("$");
      assertThat(VALIDATOR.validate(nonStrict, "这不是 JSON").errors().get(0))
          .startsWith("$:")
          .contains("不是合法 JSON");
    }

    @Test
    @DisplayName("BOM 前缀不阻碍裸 JSON 解析")
    void bomStripped() {
      StructuredOutputValidationResult result =
          VALIDATOR.validate(nonStrict, "\uFEFF" + VALID_GATE.strip());
      assertThat(result.valid()).isTrue();
      assertThat(result.strippedFence()).isFalse();
    }

    @Test
    @DisplayName("JSON 字符串值里出现反引号围栏片段时仍能正常剥离外层围栏")
    void fenceInsideJsonStringValueStillUnwraps() {
      String body =
          "{\"verdict\":\"PASS\",\"summary\":\"示例 ``` 片段\",\"blockers\":[],"
              + "\"metrics\":{},\"evidenceRefs\":[]}";
      StructuredOutputValidationResult result =
          VALIDATOR.validate(nonStrict, "```json\n" + body + "\n```");
      assertThat(result.valid()).isTrue();
      assertThat(result.strippedFence()).isTrue();
      assertThat(result.parsedJson().path("summary").asText()).isEqualTo("示例 ``` 片段");
    }
  }

  // ---------- 断言辅助：把「被拒且点名路径」写成一处 ----------

  private static void assertRejected(
      OutputSchemaSpec spec, String json, String expectedPath, String expectedKeywordFragment) {
    StructuredOutputValidationResult result = VALIDATOR.validate(spec, json);
    assertThat(result.valid()).as("样本应被拒绝: %s", json).isFalse();
    assertThat(result.parsedJson()).isNull();
    assertThat(result.errors()).isNotEmpty();
    String joined = String.join("\n", result.errors());
    assertThat(joined)
        .as("错误清单应点名路径 %s，实际: %s", expectedPath, Map.of("errors", result.errors()))
        .contains(expectedPath);
    if (expectedKeywordFragment != null) {
      assertThat(joined).contains(expectedKeywordFragment);
    }
  }
}
