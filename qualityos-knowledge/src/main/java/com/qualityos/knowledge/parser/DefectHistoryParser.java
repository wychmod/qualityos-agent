package com.qualityos.knowledge.parser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 每条缺陷记录一块完整 JSON。YAML 走 SafeConstructor。 */
public final class DefectHistoryParser {

  private static final List<String> NESTED = List.of("defects", "items", "records", "bugs");
  private static final String DEFECT_ID = "defectId";
  private static final String SEVERITY = "severity";
  private static final String MODULE = "module";
  private static final String FIX_COMMIT = "fixCommit";

  public List<QaPreparedChunk> parse(String content) {
    List<Map<String, Object>> records = StructuredRecords.read(content, NESTED);
    List<QaPreparedChunk> chunks = new ArrayList<>(records.size());
    for (Map<String, Object> record : records) {
      chunks.add(chunk(record));
    }
    return List.copyOf(chunks);
  }

  private static QaPreparedChunk chunk(Map<String, Object> record) {
    String json = BoundedYaml.write(record);
    Map<String, Object> meta = new LinkedHashMap<>();
    putText(meta, DEFECT_ID, record.get(DEFECT_ID));
    putText(meta, SEVERITY, record.get(SEVERITY));
    putText(meta, MODULE, record.get(MODULE));
    putText(meta, FIX_COMMIT, record.get(FIX_COMMIT));
    return new QaPreparedChunk(json, section(record), 1, lineCount(json), BoundedYaml.write(meta));
  }

  private static String section(Map<String, Object> record) {
    Object defectId = record.get(DEFECT_ID);
    if (defectId != null && !String.valueOf(defectId).isBlank()) {
      return String.valueOf(defectId);
    }
    Object module = record.get(MODULE);
    if (module != null && !String.valueOf(module).isBlank()) {
      return String.valueOf(module);
    }
    return "defect";
  }

  private static void putText(Map<String, Object> meta, String key, Object value) {
    if (value != null && !String.valueOf(value).isBlank()) {
      meta.put(key, String.valueOf(value));
    }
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
