package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 代码摘要按类或方法一块。支持 YAML / JSON 列表，以及 {@code FILE path SYMBOL name COMMIT sha} 文本块。 */
public final class CodeSummaryParser {

  private static final String FILE_PREFIX = "FILE ";
  private static final String SYMBOL = "SYMBOL";
  private static final String COMMIT = "COMMIT";
  private static final String FILE_PATH = "filePath";
  private static final String SYMBOL_NAME = "symbolName";
  private static final String COMMIT_SHA = "commitSha";
  private static final int HEADER_PARTS = 6;
  private static final int PATH_INDEX = 1;
  private static final int SYMBOL_WORD = 2;
  private static final int SYMBOL_INDEX = 3;
  private static final int COMMIT_WORD = 4;
  private static final int SHA_INDEX = 5;
  private static final List<String> NESTED = List.of("summaries", "items", "files", "changes");

  public List<QaPreparedChunk> parse(String content) {
    if (content == null || content.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "代码摘要不能为空");
    }
    if (content.stripLeading().startsWith(FILE_PREFIX)) {
      return fileBlocks(content);
    }
    return structured(content);
  }

  private static List<QaPreparedChunk> structured(String content) {
    List<Map<String, Object>> records = StructuredRecords.read(content, NESTED);
    List<QaPreparedChunk> chunks = new ArrayList<>(records.size());
    for (Map<String, Object> record : records) {
      chunks.add(fromRecord(record));
    }
    return List.copyOf(chunks);
  }

  private static List<QaPreparedChunk> fileBlocks(String content) {
    String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
    String[] lines = normalized.split("\n");
    List<QaPreparedChunk> chunks = new ArrayList<>();
    Map<String, String> header = null;
    StringBuilder body = new StringBuilder();
    for (String line : lines) {
      if (line.stripLeading().startsWith(FILE_PREFIX)) {
        flush(chunks, header, body);
        header = headerOf(line.trim());
        body = new StringBuilder();
      } else if (header != null) {
        if (body.length() > 0) {
          body.append('\n');
        }
        body.append(line);
      }
    }
    flush(chunks, header, body);
    if (chunks.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "代码摘要没有 FILE 块");
    }
    return List.copyOf(chunks);
  }

  private static void flush(
      List<QaPreparedChunk> chunks, Map<String, String> header, StringBuilder body) {
    if (header == null) {
      return;
    }
    Map<String, Object> record = new LinkedHashMap<>();
    record.put(FILE_PATH, header.get(FILE_PATH));
    record.put(SYMBOL_NAME, header.get(SYMBOL_NAME));
    record.put(COMMIT_SHA, header.get(COMMIT_SHA));
    record.put("body", body.toString());
    chunks.add(fromRecord(record));
  }

  private static Map<String, String> headerOf(String line) {
    String[] parts = line.split(" ");
    if (parts.length < HEADER_PARTS) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "FILE 行缺少 SYMBOL 或 COMMIT");
    }
    if (!SYMBOL.equals(parts[SYMBOL_WORD]) || !COMMIT.equals(parts[COMMIT_WORD])) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INVALID_REQUEST, "FILE 行格式应为 FILE path SYMBOL name COMMIT sha");
    }
    Map<String, String> header = new LinkedHashMap<>();
    header.put(FILE_PATH, parts[PATH_INDEX]);
    header.put(SYMBOL_NAME, parts[SYMBOL_INDEX]);
    header.put(COMMIT_SHA, parts[SHA_INDEX]);
    return header;
  }

  private static QaPreparedChunk fromRecord(Map<String, Object> record) {
    String filePath = text(record.get(FILE_PATH), record.get("path"));
    String symbolName = text(record.get(SYMBOL_NAME), record.get("symbol"));
    String commitSha = text(record.get(COMMIT_SHA), record.get("sha"));
    Map<String, Object> meta = new LinkedHashMap<>();
    if (!filePath.isBlank()) {
      meta.put(FILE_PATH, filePath);
    }
    if (!symbolName.isBlank()) {
      meta.put(SYMBOL_NAME, symbolName);
    }
    if (!commitSha.isBlank()) {
      meta.put(COMMIT_SHA, commitSha);
    }
    String json = BoundedYaml.write(record);
    return new QaPreparedChunk(
        json, section(filePath, symbolName), 1, lineCount(json), BoundedYaml.write(meta));
  }

  private static String section(String filePath, String symbolName) {
    if (filePath.isBlank()) {
      return symbolName.isBlank() ? "code" : symbolName;
    }
    if (symbolName.isBlank()) {
      return filePath;
    }
    return filePath + " " + symbolName;
  }

  private static String text(Object primary, Object fallback) {
    if (primary != null && !String.valueOf(primary).isBlank()) {
      return String.valueOf(primary);
    }
    if (fallback != null && !String.valueOf(fallback).isBlank()) {
      return String.valueOf(fallback);
    }
    return "";
  }

  private static int lineCount(String text) {
    int lines = 1;
    for (int index = 0; index < text.length(); index++) {
      if (text.charAt(index) == '\n') {
        lines++;
      }
    }
    return lines;
  }
}
