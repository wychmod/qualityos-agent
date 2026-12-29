package com.qualityos.storage.knowledge;

import com.qualityos.core.knowledge.QaChunkFilter;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * 测开检索的 WHERE 片段。只拼接非空条件并同步绑定参数：既避免值进入 SQL 文本，也避免 PostgreSQL 遇到未指定类型的 null 参数时抛出 {@code could not
 * determine data type of parameter}。标签匹配走独立的 {@code tags_json} 列， 不与解析器元数据混在模糊 LIKE 中。
 */
final class QaSearchSql {

  private static final String TAG_MATCH_SQLITE =
      " AND EXISTS (SELECT 1 FROM json_each(c.tags_json) WHERE json_each.value = ?)";
  private static final String TAG_MATCH_POSTGRES =
      " AND EXISTS (SELECT 1 FROM jsonb_array_elements_text(CAST(c.tags_json AS jsonb)) AS tag(value)"
          + " WHERE tag.value = ?)";

  private QaSearchSql() {}

  record Clause(String sql, List<Object> args) {}

  static Clause clause(QaChunkFilter filter, boolean postgres) {
    if (filter == null) {
      return new Clause("", List.of());
    }
    StringBuilder sql = new StringBuilder(" AND c.project_id = ?");
    List<Object> args = new ArrayList<>();
    args.add(filter.projectId());
    if (filter.docType() != null) {
      sql.append(" AND c.doc_type = ?");
      args.add(filter.docType());
    }
    if (filter.version() != null) {
      sql.append(" AND c.version = ?");
      args.add(filter.version());
    }
    if (filter.tag() != null) {
      sql.append(postgres ? TAG_MATCH_POSTGRES : TAG_MATCH_SQLITE);
      args.add(filter.tag());
    }
    sql.append(' ');
    return new Clause(sql.toString(), List.copyOf(args));
  }

  static int bind(PreparedStatement statement, int index, QaChunkFilter filter, boolean postgres)
      throws SQLException {
    Clause clause = clause(filter, postgres);
    for (Object arg : clause.args()) {
      statement.setString(index++, (String) arg);
    }
    return index;
  }
}
