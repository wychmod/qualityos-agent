package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按完整 {@code CREATE TABLE} 切分。注释和字符串里的分号不会截断语句；行号随扫描增量维护。 */
public final class SqlDdlParser {

  private static final String CREATE = "CREATE";
  private static final String TABLE = "TABLE";
  private static final String IF_WORD = "IF";
  private static final String NOT_WORD = "NOT";
  private static final String EXISTS_WORD = "EXISTS";
  private static final String CONSTRAINT = "CONSTRAINT";
  private static final String PRIMARY = "PRIMARY";
  private static final String FOREIGN = "FOREIGN";
  private static final String KEY = "KEY";
  private static final String REFERENCES = "REFERENCES";
  private static final String OPEN = "(";
  private static final String CLOSE = ")";
  private static final String COMMA = ",";
  private static final int MIN_CREATE_WORDS = 3;
  private static final int TABLE_NAME_INDEX = 2;
  private static final int MIN_QUOTED_LENGTH = 2;
  private static final char NEWLINE = '\n';

  public List<QaPreparedChunk> parse(String content) {
    if (content == null || content.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "SQL 不能为空");
    }
    if (content.getBytes(StandardCharsets.UTF_8).length > BoundedYaml.MAX_PAYLOAD_BYTES) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "文档超过 5 MiB 上限");
    }
    List<QaPreparedChunk> chunks = new ArrayList<>();
    for (StatementSegment segment : statements(content)) {
      List<String> words = tokens(segment.text());
      if (!isCreateTable(words)) {
        continue;
      }
      chunks.add(toChunk(segment.text(), segment.startLine(), words));
    }
    if (chunks.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "SQL 没有 CREATE TABLE");
    }
    return List.copyOf(chunks);
  }

  private static QaPreparedChunk toChunk(String statement, int startLine, List<String> words) {
    String table = tableName(words);
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("tableName", table);
    meta.put("primaryKeys", primaryKeys(words));
    meta.put("foreignKeys", foreignKeys(words));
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
    return unquote(words.get(index));
  }

  /** 支持任意列类型（VARCHAR(255)/BIGINT/JSON/UUID/DECIMAL(10,2) 等）的列级与表级主键。 */
  private static List<String> primaryKeys(List<String> words) {
    Set<String> names = new LinkedHashSet<>();
    for (List<String> segment : columnSegments(words)) {
      if (segment.isEmpty()) {
        continue;
      }
      boolean hasConstraintKeyword = keyword(segment, 0, CONSTRAINT);
      for (int index = 0; index + 1 < segment.size(); index++) {
        if (!keyword(segment, index, PRIMARY) || !keyword(segment, index + 1, KEY)) {
          continue;
        }
        if (OPEN.equals(token(segment, index + 2))) {
          names.addAll(namesUntilClose(segment, index + 2));
        } else if (!hasConstraintKeyword) {
          names.add(unquote(segment.get(0)));
        }
        break;
      }
    }
    return List.copyOf(names);
  }

  private static List<List<String>> columnSegments(List<String> words) {
    int open = -1;
    for (int index = 0; index < words.size(); index++) {
      if (OPEN.equals(words.get(index))) {
        open = index;
        break;
      }
    }
    if (open < 0) {
      return List.of();
    }
    List<List<String>> segments = new ArrayList<>();
    List<String> current = new ArrayList<>();
    int depth = 0;
    for (int index = open + 1; index < words.size(); index++) {
      String token = words.get(index);
      if (OPEN.equals(token)) {
        depth++;
        current.add(token);
        continue;
      }
      if (CLOSE.equals(token)) {
        if (depth == 0) {
          if (!current.isEmpty()) {
            segments.add(List.copyOf(current));
          }
          break;
        }
        depth--;
        current.add(token);
        continue;
      }
      if (COMMA.equals(token) && depth == 0) {
        if (!current.isEmpty()) {
          segments.add(List.copyOf(current));
          current.clear();
        }
        continue;
      }
      current.add(token);
    }
    return segments;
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
        key.put("references", unquote(token(words, close + 2)));
      }
      keys.add(key);
    }
    return List.copyOf(keys);
  }

  private static List<String> namesUntilClose(List<String> words, int start) {
    List<String> names = new ArrayList<>();
    for (int index = start; index < words.size(); index++) {
      String token = words.get(index);
      if (CLOSE.equals(token)) {
        break;
      }
      if (OPEN.equals(token) || COMMA.equals(token) || isKeyword(token)) {
        continue;
      }
      names.add(unquote(token));
    }
    return names;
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
        || AsciiCase.same(token, TABLE)
        || AsciiCase.same(token, CONSTRAINT);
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
      return token.substring(1, token.length() - 1);
    }
    int dot = token.lastIndexOf('.');
    if (dot >= 0 && dot + 1 < token.length()) {
      return token.substring(dot + 1);
    }
    return token;
  }

  private static List<StatementSegment> statements(String content) {
    List<StatementSegment> result = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    int depth = 0;
    int index = 0;
    int line = 1;
    int startLine = 1;
    boolean started = false;
    while (index < content.length()) {
      char currentChar = content.charAt(index);
      if (currentChar == '-' && nextIs(content, index, '-')) {
        int to = lineEnd(content, index);
        appendRange(content, current, index, to);
        line += newlineCount(content, index, to);
        index = to;
        continue;
      }
      if (currentChar == '/' && nextIs(content, index, '*')) {
        int to = blockEnd(content, index);
        appendRange(content, current, index, to);
        line += newlineCount(content, index, to);
        index = to;
        continue;
      }
      if (currentChar == '\'' || currentChar == '"' || currentChar == '`') {
        if (!started) {
          started = true;
          startLine = line;
        }
        int to = quotedEnd(content, index, currentChar);
        appendRange(content, current, index, to);
        line += newlineCount(content, index, to);
        index = to;
        continue;
      }
      if (!started && !Character.isWhitespace(currentChar)) {
        started = true;
        startLine = line;
      }
      current.append(currentChar);
      if (currentChar == '(') {
        depth++;
      }
      if (currentChar == ')') {
        depth = Math.max(0, depth - 1);
      }
      if (currentChar == NEWLINE) {
        line++;
      }
      if (currentChar == ';' && depth == 0) {
        result.add(new StatementSegment(current.toString(), startLine));
        current.setLength(0);
        started = false;
      }
      index++;
    }
    if (!current.toString().isBlank()) {
      result.add(new StatementSegment(current.toString(), startLine));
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
    char quote = token.charAt(0);
    if (quote != token.charAt(token.length() - 1)) {
      return false;
    }
    return quote == '"' || quote == '\'' || quote == '`';
  }

  private static void appendRange(String content, StringBuilder current, int from, int to) {
    current.append(content, from, to);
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

  private static int newlineCount(String text, int from, int to) {
    int lines = 0;
    for (int index = from; index < to; index++) {
      if (text.charAt(index) == NEWLINE) {
        lines++;
      }
    }
    return lines;
  }

  private static int newlineCount(String text) {
    return newlineCount(text, 0, text.length());
  }

  private record StatementSegment(String text, int startLine) {}
}
