package com.qualityos.web.api.dto;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 单份测开文档，或包在 {@code documents} 里的一批。项目标识不在请求体里。 */
public record QaKnowledgeDocumentBody(
    String sourceKey,
    String docType,
    String version,
    List<String> tags,
    String content,
    List<QaKnowledgeDocumentBody> documents) {

  public QaKnowledgeDocumentBody {
    tags = tags == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(tags));
    documents = documents == null ? null : Collections.unmodifiableList(new ArrayList<>(documents));
  }

  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "确认误报：构造期已复制为不可变列表（Collections.unmodifiableList 独立副本），调用方无法修改内部状态。"
              + "保留 null 元素以便控制器按 INVALID_REQUEST 400 拒绝，而不是在 JSON 反序列化期抛 NPE 500。"
              + "撤销条件：改为直接返回可变参数列表。")
  public List<String> tags() {
    return tags;
  }

  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "确认误报：构造期已复制为不可变列表（Collections.unmodifiableList 独立副本），调用方无法修改内部状态。"
              + "保留 null 元素以便控制器按 INVALID_REQUEST 400 拒绝，而不是在 JSON 反序列化期抛 NPE 500。"
              + "撤销条件：改为直接返回可变参数列表。")
  public List<QaKnowledgeDocumentBody> documents() {
    return documents;
  }
}
