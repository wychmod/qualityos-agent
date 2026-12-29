package com.qualityos.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.QaKnowledgeSearchRequest;
import com.qualityos.core.knowledge.QaKnowledgeSearchResult;
import com.qualityos.core.knowledge.QaKnowledgeService;
import com.qualityos.core.tool.SideEffectClass;
import com.qualityos.core.tool.ToolAttributes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** {@code search_qa_knowledge}：项目只来自 {@code ProjectContextHolder}，模型入参不能覆盖。 */
public final class QaKnowledgeTools {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final QaKnowledgeService service;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：QaKnowledgeService 是 Boot 注入的共享协作者，本类只调用其检索方法、不返回该字段。"
              + "撤销条件：新增返回 service 的访问器或在本类替换该引用。")
  public QaKnowledgeTools(QaKnowledgeService service, QaKnowledgeProperties properties) {
    this.service = service;
    if (properties == null) {
      throw new IllegalArgumentException("测开知识配置不能为空");
    }
  }

  @Tool(name = "search_qa_knowledge", description = "在当前项目的测开知识库中检索需求、接口、表结构、缺陷和代码摘要")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String searchQaKnowledge(
      @ToolParam(required = true, description = "检索问题") String query,
      @ToolParam(
              required = false,
              description = "文档类型：PRD_MARKDOWN、OPENAPI_SPEC、SQL_DDL、DEFECT_HISTORY、CODE_SUMMARY")
          String docType,
      @ToolParam(required = false, description = "版本，省略表示不限") String version,
      @ToolParam(required = false, description = "标签，省略表示不限") String tag,
      @ToolParam(required = false, description = "返回条数，默认 5，最多 10") Integer topK) {
    QaKnowledgeSearchResult result =
        service.search(new QaKnowledgeSearchRequest(query, docType, version, tag, topK));
    return write(result);
  }

  private static String write(QaKnowledgeSearchResult result) {
    try {
      return MAPPER.writeValueAsString(result);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "检索结果无法序列化", false, failure);
    }
  }
}
