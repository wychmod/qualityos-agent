package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 按完整 {@code CREATE TABLE} 切分。注释和字符串里的分号不会截断语句。 */
public final class SqlDdlParser {

  private static final String CREATE = "CREATE";
  private static final String TABLE = "TABLE";
  private static final String IF_WORD = "IF";
  private static final String NOT_WORD = "NOT";
  private static final String EXISTS_WORD = "EXISTS";
  private static final String PRIMARY = "PRIMARY";
  private static final String FOREIGN = "FOREIGN";
  private static final String KEY = "KEY";
  private static final String REFERENCES = "REFERENCES";
  private static final String CONSTRAINT = "CONSTRAINT";
  private static final String CLUSTERED = "CLUSTERED";
  private static final String NONCLUSTERED = "NONCLUSTERED";
  private static final String OPEN = "(";
  private static final String CLOSE = ")";
  private static final String COMMA = ",";
  private static final String DOT = ".";
  private static final int MIN_CREATE_WORDS = 3;
  private static final int TABLE_NAME_INDEX = 2;

  /** {@code name . name} 三元组里从首段走到末段的偏移。 */
  private static final int SCHEMA_STEP = 2;

  private static final int MIN_QUOTED_LENGTH = 2;
  private static final char NEWLINE = '\n';
  private static final char BRACKET_OPEN = '[';
  private static final char BRACKET_CLOSE = ']';
  private static final char DOUBLE_QUOTE = '"';
  private static final char SINGLE_QUOTE = '\'';
  private static final char BACKTICK = '`';
  private static final String ESCAPED_BRACKET = "]]";
  private static final String SINGLE_BRACKET = "]";

  public List<QaPreparedChunk> parse(String content) {
    if (content == null || content.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "SQL 不能为空");
    }
    if (content.getBytes(StandardCharsets.UTF_8).length > BoundedYaml.MAX_PAYLOAD_BYTES) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "文档超过 5 MiB 上限");
    }
    List<QaPreparedChunk> chunks = new ArrayList<>();
    int cursor = 0;
    for (String statement : statements(content)) {
      int at = content.indexOf(statement, cursor);
      if (at < 0) {
        at = cursor;
      }
      cursor = at + statement.length();
      List<String> words = tokens(statement);
      if (!isCreateTable(words)) {
        continue;
      }
      chunks.add(toChunk(content, statement, at, words));
    }
    if (chunks.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "SQL 没有 CREATE TABLE");
    }
    return List.copyOf(chunks);
  }

  private static QaPreparedChunk toChunk(
      String content, String statement, int offset, List<String> words) {
    String table = tableName(words);
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("tableName", table);
    meta.put("primaryKeys", primaryKeys(words));
    meta.put("foreignKeys", foreignKeys(words));
    int startLine = lineNumber(content, offset);
    int endLine = startLine + newlineCount(statement);
    String body = statement.trim();
    return new QaPreparedChunk(body, table, startLine, endLine, BoundedYaml.write(meta));
  }

  private static boolean isCreateTable(List<String> words) {
    if (words.size() < MIN_CREATE_WORDS) {
      return false;
    }
    return AsciiCase.same(words.get(0), CREATE) && AsciiCase.same(words.get(1), TABLE);
  }

  private static String tableName(List<String> words) {
    int index = TABLE_NAME_INDEX;
    if (keyword(words, index, IF_WORD)
        && keyword(words, index + 1, NOT_WORD)
        && keyword(words, index + 2, EXISTS_WORD)) {
      index += MIN_CREATE_WORDS;
    }
    if (index >= words.size()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "CREATE TABLE 缺少表名");
    }
    return qualifiedName(words, index);
  }

  /** 跳过任意多段 {@code name .} 前缀（{@code "db"."dbo"."orders"} / {@code [db].[dbo].[orders]}）。 */
  private static String qualifiedName(List<String> words, int start) {
    int index = start;
    while (DOT.equals(token(words, index + 1))
        && !DOT.equals(token(words, index + SCHEMA_STEP))
        && !token(words, index + SCHEMA_STEP).isEmpty()) {
      index += SCHEMA_STEP;
    }
    return unquote(token(words, index));
  }

  private static List<String> primaryKeys(List<String> words) {
    List<String> names = new ArrayList<>();
    for (int index = 0; index < words.size(); index++) {
      if (!keyword(words, index, PRIMARY) || !keyword(words, index + 1, KEY)) {
        continue;
      }
      int open = index + 2;
      if (keyword(words, open, CLUSTERED) || keyword(words, open, NONCLUSTERED)) {
        open++;
      }
      if (OPEN.equals(token(words, open))) {
        names.addAll(namesUntilClose(words, open + 1));
      } else {
        addColumnKey(names, words, index);
      }
    }
    return List.copyOf(names);
  }

  /** 列级主键的列名是该列定义的第一个词。类型括号和 NOT NULL 不能当成列名。 */
  private static void addColumnKey(List<String> names, List<String> words, int primaryIndex) {
    int index = primaryIndex - 1;
    while (index >= 0) {
      String current = words.get(index);
      if (CLOSE.equals(current)) {
        index = skipGroupBackward(words, index);
        continue;
      }
      if (OPEN.equals(current) || COMMA.equals(current)) {
        String name = token(words, index + 1);
        if (isColumnName(name)) {
          names.add(unquote(name));
        }
        return;
      }
      index--;
    }
  }

  private static int skipGroupBackward(List<String> words, int closeIndex) {
    int depth = 0;
    for (int index = closeIndex; index >= 0; index--) {
      if (CLOSE.equals(words.get(index))) {
        depth++;
      } else if (OPEN.equals(words.get(index))) {
        depth--;
        if (depth == 0) {
          return index - 1;
        }
      }
    }
    return -1;
  }

  private static boolean isColumnName(String name) {
    return !name.isEmpty()
        && !OPEN.equals(name)
        && !CLOSE.equals(name)
        && !COMMA.equals(name)
        && !isKeyword(name)
        && !isConstraintWord(name);
  }

  /** 约束关键字不能当列名；{@code first}/{@code last}/{@code desc} 等可以是合法列名。 */
  private static boolean isConstraintWord(String name) {
    return AsciiCase.same(name, CONSTRAINT)
        || AsciiCase.same(name, CLUSTERED)
        || AsciiCase.same(name, NONCLUSTERED);
  }

  private static List<Map<String, Object>> foreignKeys(List<String> words) {
    List<Map<String, Object>> keys = new ArrayList<>();
    for (int index = 0; index < words.size(); index++) {
      if (!keyword(words, index, FOREIGN) || !keyword(words, index + 1, KEY)) {
        continue;
      }
      if (!OPEN.equals(token(words, index + 2))) {
        continue;
      }
      int close = indexOfClose(words, index + 2);
      Map<String, Object> key = new LinkedHashMap<>();
      key.put("columns", namesUntilClose(words, index + MIN_CREATE_WORDS));
      if (keyword(words, close + 1, REFERENCES)) {
        key.put("references", referenceName(words, close + 2));
      }
      keys.add(key);
    }
    return List.copyOf(keys);
  }

  /** 解析括号内的逗号项：每项是“标识符 + 可选 ASC/DESC + 可选 NULLS FIRST/LAST”，只跳过修饰位置的词，first/last 等列名保留。 */
  private static List<String> namesUntilClose(List<String> words, int start) {
    List<String> names = new ArrayList<>();
    int index = start;
    while (index < words.size()) {
      String token = words.get(index);
      if (CLOSE.equals(token)) {
        break;
      }
      if (COMMA.equals(token)) {
        index++;
        continue;
      }
      if (OPEN.equals(token)) {
        index = indexOfClose(words, index) + 1;
        continue;
      }
      if (isKeyword(token) || isConstraintWord(token)) {
        index++;
        continue;
      }
      names.add(unquote(token));
      index++;
      while (index < words.size()) {
        String tail = words.get(index);
        if (COMMA.equals(tail) || CLOSE.equals(tail)) {
          break;
        }
        if (OPEN.equals(tail)) {
          index = indexOfClose(words, index) + 1;
          continue;
        }
        index++;
      }
      if (index < words.size() && COMMA.equals(words.get(index))) {
        index++;
      }
    }
    return names;
  }

  /** 外键引用表名：兼容任意多段引号/方括号 schema 前缀（{@code "db"."dbo"."orders"}）。 */
  private static String referenceName(List<String> words, int index) {
    return qualifiedName(words, index);
  }

  private static int indexOfClose(List<String> words, int openIndex) {
    int depth = 0;
    for (int index = openIndex; index < words.size(); index++) {
      if (OPEN.equals(words.get(index))) {
        depth++;
      }
      if (CLOSE.equals(words.get(index))) {
        depth--;
        if (depth == 0) {
          return index;
        }
      }
    }
    return Math.max(openIndex, words.size() - 1);
  }

  private static boolean isKeyword(String token) {
    return AsciiCase.same(token, PRIMARY)
        || AsciiCase.same(token, FOREIGN)
        || AsciiCase.same(token, KEY)
        || AsciiCase.same(token, REFERENCES)
        || AsciiCase.same(token, CREATE)
        || AsciiCase.same(token, TABLE);
  }

  private static boolean keyword(List<String> words, int index, String expected) {
    if (index < 0 || index >= words.size()) {
      return false;
    }
    return AsciiCase.same(words.get(index), expected);
  }

  private static String token(List<String> words, int index) {
    if (index < 0 || index >= words.size()) {
      return "";
    }
    return words.get(index);
  }

  private static String unquote(String token) {
    if (token.length() >= MIN_QUOTED_LENGTH && quoted(token)) {
      String inner = token.substring(1, token.length() - 1);
      char quote = token.charAt(0);
      if (quote == BRACKET_OPEN) {
        return inner.replace(ESCAPED_BRACKET, SINGLE_BRACKET);
      }
      if (quote == DOUBLE_QUOTE || quote == BACKTICK || quote == SINGLE_QUOTE) {
        return inner.replace(String.valueOf(quote) + quote, String.valueOf(quote));
      }
      return inner;
    }
    int dot = token.lastIndexOf('.');
    if (dot >= 0 && dot + 1 < token.length()) {
      return token.substring(dot + 1);
    }
    return token;
  }

  private static List<String> statements(String content) {
    List<String> result = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    int depth = 0;
    int index = 0;
    while (index < content.length()) {
      char currentChar = content.charAt(index);
      if (currentChar == '-' && nextIs(content, index, '-')) {
        index = appendUntil(content, current, index, lineEnd(content, index));
        continue;
      }
      if (currentChar == '/' && nextIs(content, index, '*')) {
        index = appendUntil(content, current, index, blockEnd(content, index));
        continue;
      }
      if (currentChar == '\'' || currentChar == '"' || currentChar == '`') {
        index = appendUntil(content, current, index, quotedEnd(content, index, currentChar));
        continue;
      }
      if (currentChar == BRACKET_OPEN) {
        index = appendUntil(content, current, index, bracketedEnd(content, index));
        continue;
      }
      if (currentChar == '(') {
        depth++;
      }
      if (currentChar == ')') {
        depth = Math.max(0, depth - 1);
      }
      current.append(currentChar);
      if (currentChar == ';' && depth == 0) {
        result.add(current.toString());
        current.setLength(0);
      }
      index++;
    }
    if (!current.toString().isBlank()) {
      result.add(current.toString());
    }
    return result;
  }

  private static List<String> tokens(String sql) {
    List<String> words = new ArrayList<>();
    int index = 0;
    while (index < sql.length()) {
      char current = sql.charAt(index);
      if (Character.isWhitespace(current)) {
        index++;
        continue;
      }
      if (current == '-' && nextIs(sql, index, '-')) {
        index = lineEnd(sql, index);
        continue;
      }
      if (current == '/' && nextIs(sql, index, '*')) {
        index = blockEnd(sql, index);
        continue;
      }
      if (current == '\'' || current == '"' || current == '`') {
        int end = quotedEnd(sql, index, current);
        words.add(sql.substring(index, end));
        index = end;
        continue;
      }
      if (current == BRACKET_OPEN) {
        int end = bracketedEnd(sql, index);
        words.add(sql.substring(index, end));
        index = end;
        continue;
      }
      if (current == '(' || current == ')' || current == ',' || current == ';') {
        words.add(String.valueOf(current));
        index++;
        continue;
      }
      int end = index + 1;
      while (end < sql.length() && isWordChar(sql.charAt(end))) {
        end++;
      }
      if (isWordChar(current)) {
        words.add(sql.substring(index, end));
      }
      index = Math.max(end, index + 1);
    }
    return words;
  }

  private static boolean isWordChar(char current) {
    boolean lower = current >= 'a' && current <= 'z';
    boolean upper = current >= 'A' && current <= 'Z';
    boolean digit = current >= '0' && current <= '9';
    boolean extra = current == '_' || current == '$' || current == '.';
    return lower || upper || digit || extra;
  }

  private static boolean quoted(String token) {
    if (token.charAt(0) == BRACKET_OPEN) {
      return token.charAt(token.length() - 1) == BRACKET_CLOSE;
    }
    char quote = token.charAt(0);
    if (quote != token.charAt(token.length() - 1)) {
      return false;
    }
    return quote == DOUBLE_QUOTE || quote == SINGLE_QUOTE || quote == BACKTICK;
  }

  private static int appendUntil(String content, StringBuilder current, int from, int to) {
    current.append(content, from, to);
    return to;
  }

  private static boolean nextIs(String text, int index, char expected) {
    return index + 1 < text.length() && text.charAt(index + 1) == expected;
  }

  private static int lineEnd(String text, int start) {
    int index = start;
    while (index < text.length() && text.charAt(index) != NEWLINE) {
      index++;
    }
    if (index < text.length()) {
      return index + 1;
    }
    return text.length();
  }

  private static int blockEnd(String text, int start) {
    int index = start + 2;
    while (index + 1 < text.length()) {
      if (text.charAt(index) == '*' && text.charAt(index + 1) == '/') {
        return index + 2;
      }
      index++;
    }
    return text.length();
  }

  /** SQL Server 方括号标识符：{@code [orders]}，转义写法是 {@code [ord]]ers]}。 */
  private static int bracketedEnd(String text, int start) {
    int index = start + 1;
    while (index < text.length()) {
      if (text.charAt(index) == BRACKET_CLOSE) {
        if (index + 1 < text.length() && text.charAt(index + 1) == BRACKET_CLOSE) {
          index += 2;
          continue;
        }
        return index + 1;
      }
      index++;
    }
    return text.length();
  }

  private static int quotedEnd(String text, int start, char quote) {
    int index = start + 1;
    while (index < text.length()) {
      if (text.charAt(index) == quote) {
        if (index + 1 < text.length() && text.charAt(index + 1) == quote) {
          index += 2;
          continue;
        }
        return index + 1;
      }
      index++;
    }
    return text.length();
  }

  private static int lineNumber(String text, int offset) {
    int line = 1;
    int end = Math.min(Math.max(0, offset), text.length());
    for (int index = 0; index < end; index++) {
      if (text.charAt(index) == '\n') {
        line++;
      }
    }
    return line;
  }

  private static int newlineCount(String text) {
    int lines = 0;
    for (int index = 0; index < text.length(); index++) {
      if (text.charAt(index) == '\n') {
        lines++;
      }
    }
    return lines;
  }
}
