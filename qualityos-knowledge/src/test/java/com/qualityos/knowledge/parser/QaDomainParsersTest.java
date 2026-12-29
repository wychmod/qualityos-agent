package com.qualityos.knowledge.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.KnowledgeIds;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.knowledge.MarkdownAwareChunker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q08-01：五种测开文档都按结构边界切分，循环 $ref 不撑爆栈。 */
class QaDomainParsersTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private QaDocumentChunkerRouter router;

  @BeforeEach
  void setUp() {
    router = new QaDocumentChunkerRouter(new MarkdownAwareChunker());
  }

  @Test
  @DisplayName("TC-Q08-01 OpenAPI 按操作切分并标记循环 $ref")
  void openApiInlinesUntilCircularRef() {
    String spec =
        """
        openapi: 3.0.3
        paths:
          /nodes:
            get:
              operationId: listNodes
              responses:
                "200":
                  content:
                    application/json:
                      schema:
                        $ref: "#/components/schemas/Node"
        components:
          schemas:
            Node:
              type: object
              properties:
                name:
                  type: string
                child:
                  $ref: "#/components/schemas/Node"
        """;

    var chunks =
        router.prepare(QaDocType.OPENAPI_SPEC, spec, "kb", "kgen", "kdoc", "openapi/nodes.yaml");

    assertThat(chunks).hasSize(1);
    assertThat(chunks.get(0).sectionPath()).isEqualTo("GET /nodes");
    assertThat(chunks.get(0).content()).contains("$circularRef");
    assertThat(chunks.get(0).content()).contains("listNodes");
    assertThat(meta(chunks.get(0)).path("operationId").asText()).isEqualTo("listNodes");
  }

  @Test
  @DisplayName("TC-Q08-01 多表 DDL 保留注释、主键和外键")
  void sqlKeepsWholeCreateTable() {
    String ddl =
        """
        -- orders table
        CREATE TABLE orders (
          id INTEGER PRIMARY KEY,
          note TEXT DEFAULT 'a;b' -- keep me;
        );
        CREATE TABLE items (
          id INTEGER PRIMARY KEY,
          order_id INTEGER,
          FOREIGN KEY (order_id) REFERENCES orders (id)
        );
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/shop.sql");

    assertThat(chunks).hasSize(2);
    assertThat(chunks.get(0).content()).contains("CREATE TABLE orders").contains("-- keep me;");
    assertThat(chunks.get(0).content()).contains("'a;b'");
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("orders");
    assertThat(meta(chunks.get(0)).path("primaryKeys").get(0).asText()).isEqualTo("id");
    assertThat(meta(chunks.get(1)).path("tableName").asText()).isEqualTo("items");
    assertThat(meta(chunks.get(1)).path("foreignKeys").get(0).path("references").asText())
        .isEqualTo("orders");
    assertThat(meta(chunks.get(1)).path("foreignKeys").get(0).path("columns").get(0).asText())
        .isEqualTo("order_id");
  }

  @Test
  @DisplayName("TC-Q08-01 缺陷、代码摘要和 PRD 各自保留结构路径")
  void defectsCodeAndPrdStayWhole() {
    String defects =
        """
        - defectId: D-1
          severity: HIGH
          module: pay
          fixCommit: abc
          detail: checkout failed
        - defectId: D-2
          severity: LOW
          module: cart
          fixCommit: def
          detail: slow list
        """;
    String code =
        """
        FILE src/Pay.java SYMBOL charge COMMIT abc123
        void charge() {}
        FILE src/Pay.java SYMBOL refund COMMIT def456
        void refund() {}
        """;
    String prd =
        """
        # Checkout
        ## Payment
        ### Card
        Pay with card.
        """;

    var defectChunks =
        router.prepare(QaDocType.DEFECT_HISTORY, defects, "kb", "kgen", "kdoc", "defects.yaml");
    var codeChunks =
        router.prepare(QaDocType.CODE_SUMMARY, code, "kb", "kgen", "kdoc", "code/pay.txt");
    var prdChunks =
        router.prepare(
            QaDocType.PRD_MARKDOWN,
            prd,
            "kb",
            "kgen",
            KnowledgeIds.newDocumentId(),
            "prd/checkout.md");

    assertThat(defectChunks).hasSize(2);
    assertThat(defectChunks.get(0).sectionPath()).isEqualTo("D-1");
    assertThat(defectChunks.get(0).content()).contains("checkout failed");
    assertThat(meta(defectChunks.get(0)).path("fixCommit").asText()).isEqualTo("abc");
    assertThat(codeChunks).hasSize(2);
    assertThat(codeChunks.get(0).sectionPath()).isEqualTo("src/Pay.java charge");
    assertThat(meta(codeChunks.get(1)).path("commitSha").asText()).isEqualTo("def456");
    assertThat(prdChunks).isNotEmpty();
    assertThat(prdChunks.get(0).sectionPath()).isEqualTo("Checkout > Payment > Card");
    assertThat(prdChunks.get(0).content()).contains("Pay with card.");
  }

  @Test
  @DisplayName("TC-Q08-01 DDL 主键支持 VARCHAR(255)/BIGINT/JSON/UUID/DECIMAL 与表级复合主键")
  void sqlPrimaryKeysHandleAllColumnTypesAndLineNumbers() {
    String ddl =
        """
        CREATE TABLE payments (
          id VARCHAR(255) PRIMARY KEY,
          amount DECIMAL(10, 2) NOT NULL,
          payload JSON,
          trace_id UUID,
          seq BIGINT NOT NULL,
          CONSTRAINT pk_payments_composite PRIMARY KEY (seq, trace_id)
        );

        CREATE TABLE refunds (
          refund_id UUID PRIMARY KEY,
          note TEXT
        );
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/pay.sql");

    assertThat(chunks).hasSize(2);
    assertThat(meta(chunks.get(0)).path("primaryKeys"))
        .extracting(JsonNode::asText)
        .containsExactly("id", "seq", "trace_id");
    assertThat(meta(chunks.get(1)).path("primaryKeys"))
        .extracting(JsonNode::asText)
        .containsExactly("refund_id");
    assertThat(chunks.get(0).startLine()).isEqualTo(1);
    assertThat(chunks.get(1).startLine()).isEqualTo(10);
    assertThat(chunks.get(1).endLine()).isGreaterThanOrEqualTo(13);
  }

  @Test
  @DisplayName("TC-Q08-01 OpenAPI 共享 $ref 缓存展开，指数 DAG 触发稳定上限错误")
  void openApiCachesSharedRefsAndCapsExponentialExpansion() {
    String shared =
        """
        openapi: 3.0.3
        paths:
          /shared:
            get:
              operationId: shared
              responses:
                "200":
                  content:
                    application/json:
                      schema:
                        type: object
                        properties:
                          left:
                            $ref: "#/components/schemas/Leaf"
                          right:
                            $ref: "#/components/schemas/Leaf"
        components:
          schemas:
            Leaf:
              type: object
              properties:
                id:
                  type: string
        """;
    var chunks =
        router.prepare(QaDocType.OPENAPI_SPEC, shared, "kb", "kgen", "kdoc", "openapi/shared.yaml");
    assertThat(chunks).hasSize(1);
    assertThat(chunks.get(0).content()).contains("\"left\"").contains("\"right\"");
    assertThat(chunks.get(0).content().split("\"Leaf\"", -1)).hasSize(1);
    assertThat(chunks.get(0).content().split("\"id\"", -1).length - 1).isEqualTo(2);

    StringBuilder components = new StringBuilder();
    for (int level = 0; level < 30; level++) {
      components
          .append("            Node")
          .append(level)
          .append(":\n              type: object\n              properties:\n");
      if (level == 29) {
        components.append("                leaf:\n                  type: string\n");
      } else {
        components
            .append("                a:\n                  $ref: \"#/components/schemas/Node")
            .append(level + 1)
            .append("\"\n");
        components
            .append("                b:\n                  $ref: \"#/components/schemas/Node")
            .append(level + 1)
            .append("\"\n");
      }
    }
    String explosive =
        """
        openapi: 3.0.3
        paths:
          /boom:
            get:
              operationId: boom
              responses:
                "200":
                  content:
                    application/json:
                      schema:
                        $ref: "#/components/schemas/Node0"
        components:
          schemas:
        """
            + components;
    assertThatThrownBy(
            () ->
                router.prepare(
                    QaDocType.OPENAPI_SPEC, explosive, "kb", "kgen", "kdoc", "openapi/boom.yaml"))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_TOO_LARGE));
  }

  @Test
  @DisplayName("TC-Q08-01 PRD 面包屑按分块结束行复用同一遍扫描结果")
  void prdUsesPrecomputedBreadcrumbsForAllChunks() {
    StringBuilder prd = new StringBuilder();
    for (int index = 1; index <= 60; index++) {
      prd.append("# Chapter ")
          .append(index)
          .append("\n\n## Section ")
          .append(index)
          .append("\n\n")
          .append("body ".repeat(120))
          .append("\n\n");
    }
    var chunks =
        router.prepare(
            QaDocType.PRD_MARKDOWN,
            prd.toString(),
            "kb",
            "kgen",
            KnowledgeIds.newDocumentId(),
            "prd/large.md");
    assertThat(chunks).hasSizeGreaterThan(1);
    for (QaPreparedChunk chunk : chunks) {
      String expected = PrdBreadcrumbs.pathThrough(prd.toString(), chunk.endLine());
      assertThat(chunk.sectionPath()).isEqualTo(expected);
    }
    QaPreparedChunk last = chunks.get(chunks.size() - 1);
    assertThat(last.sectionPath()).startsWith("Chapter 60 > Section 60");
  }

  private static JsonNode meta(QaPreparedChunk chunk) {
    try {
      return MAPPER.readTree(chunk.metadataJson());
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }
}
