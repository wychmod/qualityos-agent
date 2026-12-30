package com.qualityos.knowledge.parser;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.knowledge.KnowledgeIds;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.knowledge.MarkdownAwareChunker;
import java.util.ArrayList;
import java.util.List;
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
  @DisplayName("TC-Q08-01 列级主键在 NOT NULL 和带括号类型后仍是列名")
  void sqlColumnPrimaryKeySurvivesModifiers() {
    String ddl =
        """
        CREATE TABLE orders (
          id INTEGER NOT NULL PRIMARY KEY
        );
        CREATE TABLE payments (
          code VARCHAR(32) PRIMARY KEY
        );
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/keys.sql");

    assertThat(chunks).hasSize(2);
    assertThat(chunks.get(0).content()).contains("INTEGER NOT NULL PRIMARY KEY");
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("orders");
    assertThat(primaryKeys(chunks.get(0))).containsExactly("id");
    assertThat(chunks.get(1).content()).contains("VARCHAR(32) PRIMARY KEY");
    assertThat(meta(chunks.get(1)).path("tableName").asText()).isEqualTo("payments");
    assertThat(primaryKeys(chunks.get(1))).containsExactly("code");
  }

  @Test
  @DisplayName("TC-Q08-01 SQL Server 表级主键跳过 CLUSTERED/NONCLUSTERED 修饰词")
  void sqlServerTablePrimaryKeySkipsClusteredModifiers() {
    String ddl =
        """
        CREATE TABLE clustered_pk (
          id INT,
          CONSTRAINT pk PRIMARY KEY CLUSTERED (id)
        );
        CREATE TABLE nonclustered_pk (
          id INT,
          PRIMARY KEY NONCLUSTERED (id)
        );
        """;

    var chunks =
        router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/sqlserver.sql");

    assertThat(chunks).hasSize(2);
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("clustered_pk");
    assertThat(primaryKeys(chunks.get(0))).containsExactly("id");
    assertThat(meta(chunks.get(1)).path("tableName").asText()).isEqualTo("nonclustered_pk");
    assertThat(primaryKeys(chunks.get(1))).containsExactly("id");
  }

  @Test
  @DisplayName("TC-Q08-01 SQL Server 方括号标识符不被当成列类型括号")
  void sqlServerBracketedIdentifiersKeepTableAndPrimaryKey() {
    String ddl =
        """
        CREATE TABLE [dbo].[orders] (
          [id] INT PRIMARY KEY,
          [name] NVARCHAR(10)
        );
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/mssql.sql");

    assertThat(chunks).hasSize(1);
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("orders");
    assertThat(primaryKeys(chunks.get(0))).containsExactly("id");
    assertThat(meta(chunks.get(0)).path("foreignKeys")).isEmpty();
  }

  @Test
  @DisplayName("TC-Q08-01 引号 schema 前缀的表名与主键不串到 schema 名")
  void quotedSchemaPrefixKeepsTableAndPrimaryKey() {
    String ddl =
        """
        CREATE TABLE "public"."orders" (id INT PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS `shop`.`items` (`code` VARCHAR(8) PRIMARY KEY);
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/pg.sql");

    assertThat(chunks).hasSize(2);
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("orders");
    assertThat(primaryKeys(chunks.get(0))).containsExactly("id");
    assertThat(meta(chunks.get(1)).path("tableName").asText()).isEqualTo("items");
    assertThat(primaryKeys(chunks.get(1))).containsExactly("code");
  }

  @Test
  @DisplayName("TC-Q08-01 表级主键里的排序修饰词不被当成列名")
  void tablePrimaryKeyIgnoresSortDirection() {
    String ddl =
        "CREATE TABLE events (id INT, created_at BIGINT, PRIMARY KEY (id, created_at DESC));";

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/sort.sql");

    assertThat(chunks).hasSize(1);
    assertThat(primaryKeys(chunks.get(0))).containsExactly("id", "created_at");
  }

  @Test
  @DisplayName("TC-Q08-01 排序修饰词只在修饰位置跳过，first/last 列名保留")
  void sqlModifierWordsRemainColumnNames() {
    String ddl =
        """
        CREATE TABLE ordered_keys (
          id INT,
          first INT,
          last INT,
          CONSTRAINT pk PRIMARY KEY (id, first, last DESC NULLS LAST)
        );
        CREATE TABLE first_pk (
          first INT PRIMARY KEY
        );
        CREATE TABLE fk_names (
          first INT,
          last INT,
          FOREIGN KEY (first, last) REFERENCES parent_orders (id)
        );
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/words.sql");

    assertThat(chunks).hasSize(3);
    assertThat(primaryKeys(chunks.get(0))).containsExactly("id", "first", "last");
    assertThat(primaryKeys(chunks.get(1))).containsExactly("first");
    assertThat(meta(chunks.get(2)).path("foreignKeys").get(0).path("columns"))
        .extracting(JsonNode::asText)
        .containsExactly("first", "last");
    assertThat(meta(chunks.get(2)).path("foreignKeys").get(0).path("references").asText())
        .isEqualTo("parent_orders");
  }

  @Test
  @DisplayName("TC-Q08-01 多段 schema 前缀跳过到表名，外键引用同样处理")
  void sqlThreePartSchemaPrefixKeepsTableAndReferences() {
    String ddl =
        """
        CREATE TABLE "db"."dbo"."orders" (id INT PRIMARY KEY);
        CREATE TABLE [catalog].[dbo].[items] ([id] INT PRIMARY KEY);
        CREATE TABLE child (
          order_id INT,
          FOREIGN KEY (order_id) REFERENCES "db"."dbo"."orders" (id),
          FOREIGN KEY (order_id) REFERENCES [catalog].[dbo].[items] ([id])
        );
        """;

    var chunks =
        router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/qualified.sql");

    assertThat(chunks).hasSize(3);
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("orders");
    assertThat(meta(chunks.get(1)).path("tableName").asText()).isEqualTo("items");
    assertThat(meta(chunks.get(2)).path("foreignKeys").get(0).path("references").asText())
        .isEqualTo("orders");
    assertThat(meta(chunks.get(2)).path("foreignKeys").get(1).path("references").asText())
        .isEqualTo("items");
  }

  @Test
  @DisplayName("TC-Q08-01 SQL Server 方括号转义还原为单个右括号")
  void sqlServerBracketEscapeIsUnquoted() {
    String ddl =
        """
        CREATE TABLE [ord]]ers] (
          [i]]d] INT PRIMARY KEY,
          parent_id INT,
          FOREIGN KEY ([parent_id]) REFERENCES [ord]]ers] ([i]]d])
        );
        """;

    var chunks = router.prepare(QaDocType.SQL_DDL, ddl, "kb", "kgen", "kdoc", "schema/escape.sql");

    assertThat(chunks).hasSize(1);
    assertThat(meta(chunks.get(0)).path("tableName").asText()).isEqualTo("ord]ers");
    assertThat(primaryKeys(chunks.get(0))).containsExactly("i]d");
    assertThat(meta(chunks.get(0)).path("foreignKeys").get(0).path("references").asText())
        .isEqualTo("ord]ers");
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

  private static List<String> primaryKeys(QaPreparedChunk chunk) {
    List<String> keys = new ArrayList<>();
    meta(chunk).path("primaryKeys").forEach(node -> keys.add(node.asText()));
    return keys;
  }

  private static JsonNode meta(QaPreparedChunk chunk) {
    try {
      return MAPPER.readTree(chunk.metadataJson());
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }
}
