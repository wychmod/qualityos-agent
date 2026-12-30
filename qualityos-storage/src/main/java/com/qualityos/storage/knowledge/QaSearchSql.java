package com.qualityos.storage.knowledge;

import com.qualityos.core.knowledge.QaChunkFilter;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** 测开检索的固定 WHERE 片段。查询值只走参数绑定。 */
final class QaSearchSql {

  /** {@link #where(QaChunkFilter, boolean)} 的 tag 谓词参数个数：{@code ? IS NULL} 一个，标签值一个。 */
  private static final int TAG_SLOTS = 2;

  private QaSearchSql() {}

  static String where(QaChunkFilter filter, boolean postgres) {
    if (filter == null) {
      return "";
    }
    return " AND c.project_id = ? AND (? IS NULL OR c.doc_type = ?)"
        + " AND (? IS NULL OR c.version = ?)"
        + " AND (? IS NULL OR "
        + tagPredicate(postgres)
        + ") ";
  }

  /**
   * tag 只在 metadata_json 的 {@code tags} 数组里做精确匹配（区分大小写，SQLite 与 PostgreSQL 语义一致）。
   *
   * <p>此前用 LIKE 匹配整个 metadata_json，会把同一条 metadata 里 {@code primaryKeys} 等其它数组的元素、{@code version} /
   * {@code sourceKey} 的普通值也当成标签命中；JSON 数组函数只遍历 {@code tags}，且查询值直接参数绑定，不再需要手写 JSON 字面量与 LIKE
   * 转义（换行、制表符、引号、{@code %}、{@code _} 都能原样匹配）。
   */
  private static String tagPredicate(boolean postgres) {
    if (postgres) {
      return "jsonb_exists(c.metadata_json::jsonb -> 'tags', ?)";
    }
    return "EXISTS (SELECT 1 FROM json_each(c.metadata_json, '$.tags') AS tag WHERE tag.value = ?)";
  }

  static void addArgs(List<Object> args, QaChunkFilter filter) {
    if (filter == null) {
      return;
    }
    args.add(filter.projectId());
    args.add(filter.docType());
    args.add(filter.docType());
    args.add(filter.version());
    args.add(filter.version());
    if (filter.tag() == null) {
      for (int slot = 0; slot < TAG_SLOTS; slot++) {
        args.add(null);
      }
      return;
    }
    args.add(filter.tag());
    args.add(filter.tag());
  }

  static int bind(PreparedStatement statement, int index, QaChunkFilter filter)
      throws SQLException {
    if (filter == null) {
      return index;
    }
    statement.setString(index++, filter.projectId());
    statement.setString(index++, filter.docType());
    statement.setString(index++, filter.docType());
    statement.setString(index++, filter.version());
    statement.setString(index++, filter.version());
    if (filter.tag() == null) {
      for (int slot = 0; slot < TAG_SLOTS; slot++) {
        statement.setString(index++, null);
      }
      return index;
    }
    statement.setString(index++, filter.tag());
    statement.setString(index++, filter.tag());
    return index;
  }
}
