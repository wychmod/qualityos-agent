package com.qualityos.core.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Q03 复核：不消耗实例的 {@code $ref} 环必须在受理阶段被拒，而不是在终态校验时抛 {@link StackOverflowError}。
 *
 * <p><b>为什么这是缺陷</b>：{@code {"$ref":"#"}}、{@code {"allOf":[{"$ref":"#"}]}} 这类 Schema 在 Draft 2020-12
 * 里是 <b>合法</b>文档（语法、方言、元 Schema 全部通过），但校验时会在同一实例位置无限递归。{@code StructuredOutputValidator} 只在 {@code
 * validate} 里捕获 {@link RuntimeException}，{@code StackOverflowError} 会一路穿透 {@code ReActLoop} /
 * {@code AgentService}（两者都只兜 {@code RuntimeException}）：
 *
 * <ul>
 *   <li>同步入口返回 500，而不是 {@code FAILED / STRUCTURED_OUTPUT_INVALID}；
 *   <li>流式入口的 Error 逃出执行器任务，运行停在 {@code ACCEPTED}，只能等 60 秒看门狗收成 {@code TIMED_OUT}；
 *   <li>违反 FR-001「非法 Schema 在受理阶段 fail-closed（400 / 零模型调用）」与该方法自身注释「库异常一律归为可纠偏的 失败，不是运行崩溃」。
 * </ul>
 *
 * <p>{@code 递归树} 这类<b>由实例结构收敛</b>的环必须继续放行——把递归 Schema 一刀切禁掉会误伤合法用法。
 */
class StructuredOutputCyclicSchemaTest {

  /** 不消耗实例位置的引用环：校验必然无限递归，必须在受理阶段拒绝。 */
  private static final List<String> UNBOUNDED_CYCLES =
      List.of(
          "{\"$ref\":\"#\"}",
          "{\"allOf\":[{\"$ref\":\"#\"}]}",
          "{\"oneOf\":[{\"$ref\":\"#\"},{\"type\":\"object\"}]}",
          "{\"not\":{\"$ref\":\"#/$defs/x\"},\"$defs\":{\"x\":{\"not\":{\"$ref\":\"#/$defs/x\"}}}}",
          "{\"$ref\":\"#/$defs/a\",\"$defs\":{\"a\":{\"$ref\":\"#/$defs/b\"},\"b\":{\"$ref\":\"#/$defs/a\"}}}",
          "{\"$dynamicAnchor\":\"x\",\"$dynamicRef\":\"#x\"}",
          "{\"$anchor\":\"me\",\"$ref\":\"#me\"}");

  /**
   * 环只能经「消耗实例」的关键字够得着的形态：这些关键字本身不构成同位置边，但它们指向的子 Schema 一旦自环，
   * 校验到该实例位置时同样无限递归。只从根搜会全部漏掉（复核实测：漏网后要等终态校验触发防御性兜底才失败， 那时已经开始花模型调用，违反 FR-001 的「受理阶段 400、零模型调用」）。
   */
  private static final List<String> CYCLES_BEHIND_INSTANCE_KEYWORDS =
      List.of(
          // properties → 自环
          "{\"type\":\"object\",\"properties\":{\"p\":{\"$ref\":\"#/$defs/B\"}},"
              + "\"$defs\":{\"B\":{\"allOf\":[{\"$ref\":\"#/$defs/B\"}]}}}",
          // items → 自环
          "{\"type\":\"object\",\"properties\":{\"p\":{\"type\":\"array\","
              + "\"items\":{\"$ref\":\"#/$defs/A\"}}},\"$defs\":{\"A\":{\"oneOf\":[{\"$ref\":\"#/$defs/A\"}]}}}",
          // additionalProperties → 自环
          "{\"type\":\"object\",\"additionalProperties\":{\"$ref\":\"#/$defs/C\"},"
              + "\"$defs\":{\"C\":{\"not\":{\"$ref\":\"#/$defs/C\"}}}}",
          // 完全没被引用的死环：一旦有人后来加了引用就会爆栈，一并 fail-closed
          "{\"type\":\"object\",\"$defs\":{\"D\":{\"$ref\":\"#/$defs/D\"}}}");

  /** 结构上「看起来像环」但由实例收敛的合法 Schema：守卫绝不能误伤。 */
  private static final List<String> LEGAL_RECURSIVE_SCHEMAS =
      List.of(
          // 典型递归树（items 消耗实例）
          "{\"$defs\":{\"node\":{\"type\":\"object\",\"properties\":{\"children\":"
              + "{\"type\":\"array\",\"items\":{\"$ref\":\"#/$defs/node\"}}}}},\"$ref\":\"#/$defs/node\"}",
          // 同一目标被两个兄弟分支复用（不是环）
          "{\"$defs\":{\"s\":{\"type\":\"string\",\"minLength\":1}},"
              + "\"allOf\":[{\"properties\":{\"a\":{\"$ref\":\"#/$defs/s\"}}},"
              + "{\"properties\":{\"b\":{\"$ref\":\"#/$defs/s\"}}}]}",
          // 两个结构完全相同、但互为不同对象的子 Schema：不能按 equals 误判成同一个节点
          "{\"allOf\":[{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\"}}},"
              + "{\"type\":\"object\",\"properties\":{\"y\":{\"type\":\"string\"}}}],"
              + "\"if\":{\"properties\":{\"k\":{\"const\":1}}},\"then\":{\"required\":[\"k\"]}}");

  @Test
  @DisplayName("不消耗实例的 $ref 环在构造期即被拒（400 / 零模型调用），绝不等到终态校验才爆栈")
  void unboundedRefCyclesRejectedAtIngress() {
    StructuredOutputValidator validator = new StructuredOutputValidator();
    for (String schema : UNBOUNDED_CYCLES) {
      assertThatThrownBy(() -> new OutputSchemaSpec("cycle", "1", schema, false, 2))
          .as("schema=%s", schema)
          .isInstanceOf(InvalidSchemaException.class);
      assertThatThrownBy(() -> validator.verifySchema("cycle", schema))
          .as("schema=%s", schema)
          .isInstanceOf(InvalidSchemaException.class);
    }
  }

  @Test
  @DisplayName("环只藏在 properties / items / additionalProperties 之后也必须受理阶段拒绝（不能只从根搜）")
  void cyclesBehindInstanceKeywordsRejectedAtIngress() {
    StructuredOutputValidator validator = new StructuredOutputValidator();
    for (String schema : CYCLES_BEHIND_INSTANCE_KEYWORDS) {
      assertThatThrownBy(() -> validator.verifySchema("buried", schema))
          .as("schema=%s", schema)
          .isInstanceOf(InvalidSchemaException.class)
          .hasMessageContaining("引用环");
    }
  }

  @Test
  @DisplayName("合法递归 / 兄弟复用 / 结构相同的不同子 Schema 不被误判成环")
  void recursiveAndReusedSchemasStillAccepted() {
    StructuredOutputValidator validator = new StructuredOutputValidator();
    for (String schema : LEGAL_RECURSIVE_SCHEMAS) {
      assertThatCode(() -> validator.verifySchema("legal", schema))
          .as("schema=%s", schema)
          .doesNotThrowAnyException();
    }
  }

  @Test
  @DisplayName("经内置目录 / 内联两种入口进来都同样被拒（REST 400 与 CLI 退出码 2 的共用路径）")
  void catalogPathAlsoRejectsCycle() {
    QaSchemaCatalog catalog = new QaSchemaCatalog();
    for (String schema : UNBOUNDED_CYCLES) {
      assertThatThrownBy(() -> catalog.resolve("custom", schema, false, 2))
          .as("schema=%s", schema)
          .isInstanceOf(InvalidSchemaException.class);
    }
  }

  @Test
  @DisplayName("校验阶段仍兜住 StackOverflowError：库异常一律归为可纠偏失败，绝不让 Error 穿透运行")
  void validationNeverLetsStackOverflowEscape() {
    StructuredOutputValidator validator = new StructuredOutputValidator();
    // 绕过构造期检查直接喂一个环状 Schema：模拟「将来有人放松了 ingress 检查」的回归。
    OutputSchemaSpec cyclic = org.mockito.Mockito.mock(OutputSchemaSpec.class);
    org.mockito.Mockito.when(cyclic.name()).thenReturn("cyc");
    org.mockito.Mockito.when(cyclic.jsonSchema()).thenReturn("{\"$ref\":\"#\"}");
    org.mockito.Mockito.when(cyclic.strict()).thenReturn(false);
    org.mockito.Mockito.when(cyclic.maxRepairAttempts()).thenReturn(2);
    assertThatCode(() -> validator.validate(cyclic, "{}"))
        .as("validate 必须返回校验结果，而不是抛 StackOverflowError")
        .doesNotThrowAnyException();
    StructuredOutputValidationResult result = validator.validate(cyclic, "{}");
    assertThat(result.valid()).isFalse();
    assertThat(result.errors()).isNotEmpty();
  }

  @Test
  @DisplayName("由实例结构收敛的递归树 Schema 必须继续放行且能校验多层实例")
  void instanceGuardedRecursionStillAllowed() {
    StructuredOutputValidator validator = new StructuredOutputValidator();
    String tree =
        """
        {"$schema":"https://json-schema.org/draft/2020-12/schema",
         "$defs":{"node":{"type":"object","additionalProperties":false,
                          "properties":{"name":{"type":"string"},
                                        "children":{"type":"array","items":{"$ref":"#/$defs/node"}}}}},
         "$ref":"#/$defs/node"}
        """;
    OutputSchemaSpec spec = new OutputSchemaSpec("tree", "1", tree, false, 2);
    assertThat(
            validator
                .validate(spec, "{\"name\":\"a\",\"children\":[{\"name\":\"b\",\"children\":[]}]}")
                .valid())
        .isTrue();
    assertThat(validator.validate(spec, "{\"name\":\"a\",\"children\":[{\"name\":2}]}").valid())
        .isFalse();
  }

  @Test
  @DisplayName("内置 Schema 目录自检：全部内置 Schema 都不含无界环（守卫不会误伤内置契约）")
  void builtInSchemasAreAcyclic() {
    StructuredOutputValidator validator = new StructuredOutputValidator();
    for (String name : QaSchemaCatalog.BUILT_IN_NAMES) {
      assertThatCode(
              () -> validator.verifySchema(name, QaSchemaCatalog.shared().builtInSchema(name)))
          .as("schema=%s", name)
          .doesNotThrowAnyException();
    }
  }
}
