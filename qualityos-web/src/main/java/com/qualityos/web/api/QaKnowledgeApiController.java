package com.qualityos.web.api;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.core.knowledge.QaDocumentIngestRequest;
import com.qualityos.core.knowledge.QaKnowledgeSearchRequest;
import com.qualityos.core.knowledge.QaKnowledgeService;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.web.api.dto.QaKnowledgeDocumentBody;
import com.qualityos.web.api.dto.QaKnowledgeSearchBody;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 测开知识文档与检索。与 063 的 {@code /api/v1/knowledge-bases} 分开。 */
@RestController
@RequestMapping("/api/v1/knowledge")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "本组端点先过 AccessAuthorizer.requireAuthenticated，再按主体 permitsProject 拒绝越权项目；"
            + "SPRING_ENDPOINT 是无认证部署前提的通用提示，不适用于本控制器。")
public class QaKnowledgeApiController {

  private final QaKnowledgeService service;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：QaKnowledgeService 与 AccessAuthorizer 是注入的共享协作者，本类不返回也不修改其内部集合。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public QaKnowledgeApiController(
      QaKnowledgeService service, AccessAuthorizer authorizer, SecurityProperties security) {
    this.service = service;
    this.authorizer = authorizer;
    this.enforced = security != null && security.enforced();
  }

  @PostMapping("/documents")
  public ApiResponse<Object> ingest(
      HttpServletRequest request, @RequestBody(required = false) QaKnowledgeDocumentBody body) {
    try (ProjectContextHolder.Scope ignored = authorize(request)) {
      if (body == null) {
        throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "请求体不能为空");
      }
      if (body.documents() != null) {
        return ApiResponse.ok(service.ingestAll(toRequests(body.documents())));
      }
      return ApiResponse.ok(service.ingest(toRequest(body)));
    }
  }

  @GetMapping("/documents")
  public ApiResponse<Object> list(
      HttpServletRequest request,
      @RequestParam(required = false) String docType,
      @RequestParam(required = false) String version,
      @RequestParam(required = false) String sourceKey) {
    try (ProjectContextHolder.Scope ignored = authorize(request)) {
      return ApiResponse.ok(service.list(docType, version, sourceKey));
    }
  }

  @DeleteMapping("/documents/{docId}")
  public ApiResponse<Void> delete(HttpServletRequest request, @PathVariable String docId) {
    try (ProjectContextHolder.Scope ignored = authorize(request)) {
      service.delete(docId);
      return ApiResponse.ok(null);
    }
  }

  @PostMapping("/search")
  public ApiResponse<Object> search(
      HttpServletRequest request, @RequestBody(required = false) QaKnowledgeSearchBody body) {
    try (ProjectContextHolder.Scope ignored = authorize(request)) {
      if (body == null) {
        throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "请求体不能为空");
      }
      return ApiResponse.ok(
          service.search(
              new QaKnowledgeSearchRequest(
                  body.query(), body.docType(), body.version(), body.tag(), body.topK())));
    }
  }

  private ProjectContextHolder.Scope authorize(HttpServletRequest request) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    ProjectContextHolder.Scope scope =
        ProjectScopeRequestSupport.reconcile(request, null, null, principal, enforced);
    ProjectContext active = ProjectContextHolder.current();
    if (!principal.permitsProject(active.projectId(), active.env())) {
      scope.close();
      throw new ForbiddenException("无权访问项目 " + active.projectId());
    }
    return scope;
  }

  private static List<QaDocumentIngestRequest> toRequests(List<QaKnowledgeDocumentBody> documents) {
    List<QaDocumentIngestRequest> requests = new ArrayList<>();
    for (QaKnowledgeDocumentBody document : documents) {
      if (document == null) {
        throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "documents 不能包含空值");
      }
      requests.add(toRequest(document));
    }
    return requests;
  }

  private static QaDocumentIngestRequest toRequest(QaKnowledgeDocumentBody body) {
    QaDocType type = QaDocType.parseOptional(body.docType());
    if (type == null) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "docType 不能为空");
    }
    return new QaDocumentIngestRequest(
        body.sourceKey(), type, body.version(), body.tags(), body.content());
  }
}
