package com.qualityos.knowledge.parser;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.knowledge.MarkdownAwareChunker;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q08-01：共享 {@code $ref} 的展开必须有界，不能随层数指数膨胀。 */
class OpenApiSpecRefBudgetTest {

  private QaDocumentChunkerRouter router;

  @BeforeEach
  void setUp() {
    router = new QaDocumentChunkerRouter(new MarkdownAwareChunker());
  }

  @Test
  @DisplayName("TC-Q08-01 分层共享 $ref 不随层数指数膨胀")
  void nestedSharedRefsStayBounded() {
    String spec = fanOutSpec(20);

    var chunks =
        router.prepare(QaDocType.OPENAPI_SPEC, spec, "kb", "kgen", "kdoc", "openapi/shared.yaml");

    assertThat(chunks).hasSize(1);
    // 输入约 3 KB；两条分支各 20 层共享 $ref 原样展开是 2^20 份叶子（实测约 60 MB），这里必须有界。
    assertThat(chunks.get(0).content().length()).isLessThan(BoundedYaml.MAX_PAYLOAD_BYTES);
    assertThat(chunks.get(0).content()).contains("$refLimitExceeded");
  }

  @Test
  @DisplayName("TC-Q08-01 普通共享 $ref 仍完整内联")
  void shallowSharedRefsStayInlined() {
    String spec =
        """
        openapi: 3.0.3
        paths:
          /pets:
            get:
              operationId: listPets
              responses:
                "200":
                  content:
                    application/json:
                      schema:
                        type: object
                        properties:
                          first: { $ref: "#/components/schemas/Pet" }
                          second: { $ref: "#/components/schemas/Pet" }
        components:
          schemas:
            Pet:
              type: object
              properties:
                name: { type: string }
        """;

    var chunks =
        router.prepare(QaDocType.OPENAPI_SPEC, spec, "kb", "kgen", "kdoc", "openapi/pets.yaml");

    assertThat(chunks).hasSize(1);
    assertThat(chunks.get(0).content()).contains("\"name\"").doesNotContain("$refLimitExceeded");
  }

  @Test
  @DisplayName("TC-Q08-01 大共享 schema 多次引用按节点与字节预算截断")
  void largeSharedSchemaReferencedManyTimesStaysBounded() {
    String spec = sharedSchemaSpec(400, 300);
    assertThat(spec.getBytes(StandardCharsets.UTF_8).length).isLessThan(64 * 1024);

    var chunks =
        router.prepare(
            QaDocType.OPENAPI_SPEC, spec, "kb", "kgen", "kdoc", "openapi/bulk-shared.yaml");

    assertThat(chunks).hasSize(1);
    byte[] content = chunks.get(0).content().getBytes(StandardCharsets.UTF_8);
    assertThat(content.length).isLessThanOrEqualTo(1024 * 1024);
    assertThat(chunks.get(0).content()).contains("$refLimitExceeded");
  }

  @Test
  @DisplayName("TC-Q08-01 单操作超大字段序列化结果受字节上限约束")
  void oversizedOperationScalarIsTruncated() {
    String spec =
        "openapi: 3.0.3\npaths:\n  /huge:\n    get:\n      operationId: huge\n"
            + "      description: "
            + "x".repeat(1_500_000)
            + "\n      responses:\n        \"200\":\n          description: ok\n";

    var chunks =
        router.prepare(QaDocType.OPENAPI_SPEC, spec, "kb", "kgen", "kdoc", "openapi/huge.yaml");

    assertThat(chunks).hasSize(1);
    assertThat(chunks.get(0).content().getBytes(StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(1024 * 1024);
    assertThat(chunks.get(0).content()).contains("$truncated");
  }

  @Test
  @DisplayName("TC-Q08-01 两万层线性 $ref 链受深度上限保护不栈溢出")
  void deepLinearRefChainStopsAtDepthLimit() {
    String spec = linearRefChainSpec(20_000);

    var chunks =
        router.prepare(
            QaDocType.OPENAPI_SPEC, spec, "kb", "kgen", "kdoc", "openapi/deep-chain.yaml");

    assertThat(chunks).hasSize(1);
    assertThat(chunks.get(0).content()).contains("$refLimitExceeded");
    assertThat(chunks.get(0).content().getBytes(StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(1024 * 1024);
  }

  private static String sharedSchemaSpec(int refs, int fields) {
    StringBuilder spec = new StringBuilder();
    spec.append("openapi: 3.0.3\npaths:\n  /bulk:\n    get:\n      operationId: bulk\n");
    spec.append("      responses:\n        \"200\":\n          content:\n");
    spec.append("            application/json:\n              schema:\n");
    spec.append("                type: object\n                properties:\n");
    for (int index = 0; index < refs; index++) {
      spec.append("                  p")
          .append(index)
          .append(": { $ref: \"#/components/schemas/Wide\" }\n");
    }
    spec.append("components:\n  schemas:\n    Wide:\n      type: object\n      properties:\n");
    for (int index = 0; index < fields; index++) {
      spec.append("        f")
          .append(index)
          .append(": { type: string, description: \"field ")
          .append(index)
          .append("\" }\n");
    }
    return spec.toString();
  }

  private static String linearRefChainSpec(int depth) {
    StringBuilder spec = new StringBuilder();
    spec.append("openapi: 3.0.3\npaths:\n  /chain:\n    get:\n      operationId: chain\n");
    spec.append("      responses:\n        \"200\":\n          content:\n");
    spec.append("            application/json:\n              schema:\n");
    spec.append("                $ref: \"#/components/schemas/L0\"\n");
    spec.append("components:\n  schemas:\n");
    for (int level = 0; level < depth; level++) {
      spec.append("    L")
          .append(level)
          .append(":\n      $ref: \"#/components/schemas/L")
          .append(level + 1)
          .append("\"\n");
    }
    spec.append("    L").append(depth).append(": { type: string }\n");
    return spec.toString();
  }

  private static String fanOutSpec(int depth) {
    StringBuilder spec = new StringBuilder();
    spec.append("openapi: 3.0.3\npaths:\n  /x:\n    get:\n      operationId: op\n");
    spec.append("      responses:\n        \"200\":\n          content:\n");
    spec.append("            application/json:\n              schema:\n");
    spec.append("                $ref: \"#/components/schemas/L0\"\n");
    spec.append("components:\n  schemas:\n");
    for (int level = 0; level < depth; level++) {
      spec.append("    L").append(level).append(":\n      type: object\n      properties:\n");
      spec.append("        a: { $ref: \"#/components/schemas/L").append(level + 1).append("\" }\n");
      spec.append("        b: { $ref: \"#/components/schemas/L").append(level + 1).append("\" }\n");
    }
    spec.append("    L").append(depth).append(": { type: string }\n");
    return spec.toString();
  }
}
