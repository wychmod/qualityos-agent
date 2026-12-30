package com.qualityos.storage.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.knowledge.QaChunkFilter;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** tag 过滤在 SQLite / PostgreSQL 两个方言下都限定在 tags 数组内，且占位符与参数一一对应。 */
class QaSearchSqlTest {

  @Test
  @DisplayName("SQLite 用 json_each，PostgreSQL 用 jsonb_exists 匹配 tags 数组元素")
  void tagPredicateUsesDialectJsonArrays() {
    QaChunkFilter filter = new QaChunkFilter("order", "PRD_MARKDOWN", "1", "billing");

    String sqlite = QaSearchSql.where(filter, false);
    String postgres = QaSearchSql.where(filter, true);

    assertThat(sqlite).contains("json_each(c.metadata_json, '$.tags')").doesNotContain("LIKE");
    assertThat(postgres).contains("jsonb_exists(c.metadata_json::jsonb -> 'tags'");

    for (String sql : List.of(sqlite, postgres)) {
      assertThat(questionMarks(sql)).isEqualTo(args(filter).size());
    }
  }

  @Test
  @DisplayName("tag 为空时仍保留占位符与参数数量一致")
  void nullTagKeepsPlaceholderCount() {
    QaChunkFilter filter = new QaChunkFilter("order", null, null, null);

    for (boolean postgres : List.of(false, true)) {
      String sql = QaSearchSql.where(filter, postgres);
      List<Object> args = args(filter);
      assertThat(questionMarks(sql)).isEqualTo(args.size());
      assertThat(args.subList(1, args.size())).allMatch(java.util.Objects::isNull);
    }
  }

  private static List<Object> args(QaChunkFilter filter) {
    List<Object> args = new ArrayList<>();
    QaSearchSql.addArgs(args, filter);
    return args;
  }

  private static int questionMarks(String sql) {
    int count = 0;
    for (int index = 0; index < sql.length(); index++) {
      if (sql.charAt(index) == '?') {
        count++;
      }
    }
    return count;
  }
}
