package com.qualityos.storage.knowledge;

import com.qualityos.core.knowledge.QaChunkFilter;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** 测开检索的固定 WHERE 片段。查询值只走参数绑定。 */
final class QaSearchSql {

  private static final String TAG_PRESENT = "tag";

  /** {@link #TAG_PREDICATE} 里的参数个数：{@code ? IS NULL} 一个，加四个 LIKE 模式。 */
  private static final int TAG_SLOTS = 5;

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
        + " AND (? IS NULL OR "
        + TAG_PREDICATE
        + ") ";
  }

  /** 标签既可能是数组首元素，也可能跟在别的元素后面；标签值既可能在数组中间，也可能是数组最后一个元素（后面紧跟 {@code ]}）。 两种前缀 × 两种后缀共四个占位符。 */
  private static final String TAG_PREDICATE =
      "(c.metadata_json LIKE ? ESCAPE '\\' OR c.metadata_json LIKE ? ESCAPE '\\'"
          + " OR c.metadata_json LIKE ? ESCAPE '\\' OR c.metadata_json LIKE ? ESCAPE '\\')";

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
    args.add(TAG_PRESENT);
    for (String pattern : tagPatterns(filter.tag())) {
      args.add(pattern);
    }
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
    statement.setString(index++, TAG_PRESENT);
    for (String pattern : tagPatterns(filter.tag())) {
      statement.setString(index++, pattern);
    }
    return index;
  }

  /**
   * 标签只做整元素匹配：元素前面必是 {@code [}（首元素）或 {@code ,}（后续元素），后面必是 {@code ,} 或 {@code ]}。
   *
   * <p>此前用的 {@code %"tag"%} 既会把同一条 metadata 里 {@code "version":"1"}、{@code "sourceKey":"..."}
   * 这类普通字段值 当标签命中，也会让 {@code bill} 命中 {@code ["billing"]}。两种前缀 × 两种后缀共四个模式。
   */
  private static List<String> tagPatterns(String tag) {
    String literal = jsonStringLiteral(tag);
    return List.of(
        LIKE_PERCENT + "[" + literal + "," + LIKE_PERCENT,
        LIKE_PERCENT + "[" + literal + "]" + LIKE_PERCENT,
        LIKE_PERCENT + "," + literal + "," + LIKE_PERCENT,
        LIKE_PERCENT + "," + literal + "]" + LIKE_PERCENT);
  }

  /**
   * 标签在 metadata JSON 里的字符串字面量，再整体按 LIKE 规则转义。
   *
   * <p>两侧引号是 JSON 结构，<b>不能</b> 转义（Jackson 存的就是 {@code ["billing"]}）；只有标签值自身里的 {@code \}、 {@code "}
   * 和控制字符需要按 JSON 规则转义。
   */
  private static String jsonStringLiteral(String value) {
    StringBuilder json = new StringBuilder(value.length() + 2);
    json.append('"');
    for (int i = 0; i < value.length(); i++) {
      char current = value.charAt(i);
      if (current == '"' || current == LIKE_ESCAPE) {
        json.append(LIKE_ESCAPE).append(current);
      } else if (current < ' ') {
        // 控制字符按 JSON 的 unicode 转义写法（反斜杠 + u00 + 两位十六进制）写出；只处理 < 0x20，高位恒为 0。
        json.append("\\u00")
            .append(Character.forDigit(current >> 4, 16))
            .append(Character.forDigit(current & 0xF, 16));
      } else {
        json.append(current);
      }
    }
    json.append('"');
    StringBuilder like = new StringBuilder(json.length());
    for (int i = 0; i < json.length(); i++) {
      char current = json.charAt(i);
      if (current == LIKE_ESCAPE || current == LIKE_PERCENT || current == LIKE_UNDERSCORE) {
        like.append(LIKE_ESCAPE);
      }
      like.append(current);
    }
    return like.toString();
  }
}
