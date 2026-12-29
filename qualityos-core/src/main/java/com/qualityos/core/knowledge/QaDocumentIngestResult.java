package com.qualityos.core.knowledge;

/** 摄取结果。{@code status} 取 INDEXED、SKIPPED_UNCHANGED、REPLACED 或仅元数据变更的 UPDATED。 */
public record QaDocumentIngestResult(
    String docId, String sourceKey, String status, int chunkCount, String sha256) {

  public static final String INDEXED = "INDEXED";
  public static final String SKIPPED_UNCHANGED = "SKIPPED_UNCHANGED";
  public static final String REPLACED = "REPLACED";
  public static final String UPDATED = "UPDATED";

  public QaDocumentIngestResult {
    if (chunkCount < 0) {
      throw new IllegalArgumentException("chunkCount 不能为负");
    }
  }
}
