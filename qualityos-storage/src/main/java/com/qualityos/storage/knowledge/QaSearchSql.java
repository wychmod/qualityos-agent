package com.qualityos.storage.knowledge;

import com.qualityos.core.knowledge.QaChunkFilter;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** 测开检索的固定 WHERE 片段。查询值只走参数绑定。 */
final class QaSearchSql {

  private static final String TAG_PRESENT = "tag";
  private static final char LIKE_ESCAPE = '\\';
  private static final char LIKE_PERCENT = '%';
  private static final char LIKE_UNDERSCORE = '_';

  private QaSearchSql() {}

  static String where(QaChunkFilter filter) {
    if (filter == null) {
      return "";
    }
    return " AND c.project_id = ? AND (? IS NULL OR c.doc_type = ?)"
        + " AND (? IS NULL OR c.version = ?)"
        + " AND (? IS NULL OR c.metadata_json LIKE ? ESCAPE '\\') ";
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
      args.add(null);
      args.add(null);
      return;
    }
    args.add(TAG_PRESENT);
    args.add(quotedLike(filter.tag()));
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
      statement.setString(index++, null);
      statement.setString(index++, null);
      return index;
    }
    statement.setString(index++, TAG_PRESENT);
    statement.setString(index++, quotedLike(filter.tag()));
    return index;
  }

  private static String quotedLike(String tag) {
    StringBuilder out = new StringBuilder();
    out.append(LIKE_PERCENT).append('"');
    for (int i = 0; i < tag.length(); i++) {
      char current = tag.charAt(i);
      if (current == LIKE_ESCAPE || current == LIKE_PERCENT || current == LIKE_UNDERSCORE) {
        out.append(LIKE_ESCAPE);
      }
      out.append(current);
    }
    out.append('"').append(LIKE_PERCENT);
    return out.toString();
  }
}
