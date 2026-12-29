package com.qualityos.web.api;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactCategory;
import com.qualityos.core.artifact.ArtifactIds;
import com.qualityos.core.artifact.ArtifactRetentionMode;
import com.qualityos.core.artifact.ArtifactStorageException;
import com.qualityos.core.artifact.ArtifactStore;
import com.qualityos.core.artifact.EvidenceType;
import com.qualityos.core.artifact.TemporaryArtifact;
import com.qualityos.core.artifact.TestEvidence;
import com.qualityos.core.artifact.TestEvidenceStore;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.RunAction;
import com.qualityos.web.api.dto.PresignTtl;
import com.qualityos.web.api.dto.TestEvidenceView;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.error.ResourceNotFoundException;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 永久测试证据端点（PRD-Q05 / 契约 §4）。
 *
 * <p>{@code POST /api/v1/evidences} 登记一条证据（{@code multipart/form-data}），{@code GET
 * /api/v1/evidences} 按 {@code buildId} / {@code runId} / {@code caseId} 查询，{@code GET
 * /api/v1/evidences/{id}/content} 下载字节。
 *
 * <p>三处硬约束：
 *
 * <ol>
 *   <li><b>永久保护</b>：登记时 {@code temporary_artifacts.retention_mode} 恒为 {@code PERMANENT}、 {@code
 *       category} 恒为 {@code TEST_EVIDENCE}，034 的清理预览与执行因此永不触及它；
 *   <li><b>作用域</b>：与媒体端点同一口径——认证 → {@code reconcile}（400 / 403）→ {@code matchesProjectScope} （跨项目
 *       403）；带 {@code runId} 时再加 {@code requireRunAccess}；
 *   <li><b>字节不进 JSON</b>：上传只回元数据，下载走流式响应并固定 {@code nosniff} + {@code no-store}。
 * </ol>
 */
@RestController
@RequestMapping("/api/v1/evidences")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "CT_CONSTRUCTOR_THROW"},
    justification =
        "本组端点先过 018 AccessAuthorizer.requireAuthenticated，再逐条做作用域与对象级校验；"
            + "SPRING_ENDPOINT 针对的是「无认证部署」这一通用提示，不适用于本控制器。"
            + "CT_CONSTRUCTOR_THROW 同样是误报：构造器只做字段赋值与一次空值归一，自身不抛异常。"
            + "撤销条件：构造器开始执行可失败的副作用或把 this 传出。")
public class TestEvidenceApiController {

  private static final Logger LOG = LoggerFactory.getLogger(TestEvidenceApiController.class);

  /** 列表条数上限。 */
  private static final int MAX_LIMIT = 100;

  /** 单条证据的体积上限：与 Spring multipart 的 25MB 单文件上限保持一致。 */
  public static final long MAX_EVIDENCE_BYTES = 25L * 1024L * 1024L;

  /** buildId / caseId / mime 的列宽上限（与 V27 表结构一致，避免 PostgreSQL 超长 500 与孤儿行）。 */
  private static final int MAX_LABEL_LENGTH = 128;

  private static final int MAX_MIME_LENGTH = 128;

  /** 浏览器对未知类型上传时的缺省 MIME：视为「未声明」，回落证据类型的缺省值。 */
  private static final String GENERIC_MIME = "application/octet-stream";

  private final TestEvidenceStore evidenceStore;
  private final ArtifactStore artifactStore;
  private final ArtifactBlobStore blobStore;
  private final RunStore runStore;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;
  private final Clock clock;
  private final Duration presignTtl;

  /**
   * 登记行的 {@code workspace_key}。
   *
   * <p>{@link com.qualityos.storage.artifact.JpaArtifactStore} 落库时<b>自身</b>就写入装配根的 {@code
   * artifactWorkspaceKey}，因此这里的值只是「调用方视角的工作区标识」，不参与 034 的可见性判定； 传 {@code default}
   * 而不是伪造一个哈希，是为了让误读时一眼看出这是入口层占位值。
   */
  private static final String CALLER_WORKSPACE_KEY = "default";

  /**
   * 轻量装配（无运行存储）：带 {@code runId} 的请求会 404 而不是静默跳过对象级授权。
   *
   * @param evidenceStore 证据存储
   * @param artifactStore 034 产物存储（登记永久保护行）
   * @param blobStore 字节存储端
   * @param authorizer 对象级授权
   */
  public TestEvidenceApiController(
      TestEvidenceStore evidenceStore,
      ArtifactStore artifactStore,
      ArtifactBlobStore blobStore,
      AccessAuthorizer authorizer) {
    this(evidenceStore, artifactStore, blobStore, null, authorizer, false, null, null);
  }

  /**
   * 完整装配。
   *
   * @param runStore 运行存储（带 {@code runId} 时的对象级授权）；null 表示不校验
   * @param enforced 是否强制认证
   * @param clock 时钟
   * @param presignTtl 预签名有效期（S3 后端用）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的共享协作者（存储 / 授权器 / 时钟），本类不返回它们也不修改其内部集合。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public TestEvidenceApiController(
      TestEvidenceStore evidenceStore,
      ArtifactStore artifactStore,
      ArtifactBlobStore blobStore,
      RunStore runStore,
      AccessAuthorizer authorizer,
      boolean enforced,
      Clock clock,
      Duration presignTtl) {
    this.evidenceStore = evidenceStore;
    this.artifactStore = artifactStore;
    this.blobStore = blobStore;
    this.runStore = runStore;
    this.authorizer = authorizer;
    this.enforced = enforced;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.presignTtl = presignTtl == null ? Duration.ofMinutes(15) : presignTtl;
  }

  /**
   * 生产装配：由安全配置决定 enforced；预签名有效期由 {@code qualityos.evidence.s3.presign-ttl-seconds} 在装配根转成 {@link
   * Duration} Bean（web 模块不反向依赖 boot 的配置类）。
   *
   * @param presignTtlProvider 预签名有效期；缺失时用契约默认 15 分钟
   */
  @org.springframework.beans.factory.annotation.Autowired
  public TestEvidenceApiController(
      TestEvidenceStore evidenceStore,
      ArtifactStore artifactStore,
      ArtifactBlobStore blobStore,
      ObjectProvider<RunStore> runStore,
      AccessAuthorizer authorizer,
      SecurityProperties securityProperties,
      Clock clock,
      ObjectProvider<PresignTtl> presignTtlProvider) {
    this(
        evidenceStore,
        artifactStore,
        blobStore,
        runStore.getIfAvailable(),
        authorizer,
        securityProperties.enforced(),
        clock,
        presignTtlOf(presignTtlProvider.getIfAvailable()));
  }

  private static Duration presignTtlOf(com.qualityos.web.api.dto.PresignTtl holder) {
    return holder == null || holder.ttl() == null ? Duration.ofMinutes(15) : holder.ttl();
  }

  /**
   * 登记一条永久测试证据。
   *
   * <p>顺序：认证 → 作用域对账 → 证据类型 → 可选 {@code runId} 的对象级授权 → 元数据校验 → 读字节 → 落 blob → 登记 034 产物 →
   * 登记证据行。任何一步失败都不留半条记录（blob 已写而登记失败时删掉刚写的对象，并清理已提交的产物行）。
   */
  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<ApiResponse<TestEvidenceView>> upload(
      @RequestParam(name = "file", required = false) MultipartFile file,
      @RequestParam(name = "evidenceType", required = false) String evidenceType,
      @RequestParam(name = "runId", required = false) String runId,
      @RequestParam(name = "buildId", required = false) String buildId,
      @RequestParam(name = "caseId", required = false) String caseId,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("file 不能为空");
    }
    EvidenceType type = requireEvidenceType(evidenceType);
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(httpRequest, null, null, principal, enforced)) {
      ProjectContext scope = ProjectContextHolder.current();
      String requestedRun = blankToNull(runId);
      if (requestedRun != null) {
        requireRunAccess(principal, requestedRun);
      }
      String normalizedBuildId = validateOptionalLabel(buildId, "buildId", MAX_LABEL_LENGTH);
      String normalizedCaseId = validateOptionalLabel(caseId, "caseId", MAX_LABEL_LENGTH);
      String mimeType = validateMime(resolveMime(file, type));
      byte[] bytes = readBytes(file);
      String evidenceId = ArtifactIds.newEvidenceId();
      String blobKey = blobKeyOf(scope, evidenceId);
      ArtifactBlobStore.PutResult put = blobStore.put(blobKey, bytes, mimeType);
      TestEvidence saved =
          registerEvidence(
              scope,
              requestedRun,
              normalizedBuildId,
              normalizedCaseId,
              type,
              mimeType,
              evidenceId,
              blobKey,
              put);
      LOG.info(
          "测试证据已登记：evidenceId={} type={} bytes={} buildId={}",
          safe(saved.evidenceId()),
          saved.evidenceType().name(),
          Long.toString(saved.sizeBytes()),
          safe(saved.buildId()));
      response.setHeader("Cache-Control", "no-store");
      return ResponseEntity.status(HttpStatus.CREATED)
          .contentType(MediaType.APPLICATION_JSON)
          .body(ApiResponse.ok(TestEvidenceView.from(saved, downloadUrlOf(saved))));
    }
  }

  /** 读上传字节并做体积上限校验（超过单文件上限一律 400，零落盘）。 */
  private static byte[] readBytes(MultipartFile file) {
    byte[] bytes;
    try {
      bytes = file.getBytes();
    } catch (IOException unreadable) {
      throw new IllegalArgumentException("证据文件读取失败");
    }
    if (bytes.length > MAX_EVIDENCE_BYTES) {
      throw new IllegalArgumentException("证据文件超过单文件上限（25 MiB）");
    }
    return bytes;
  }

  /** buildId / caseId：可空，去空白后不得超过列宽且不得包含控制字符。 */
  private static String validateOptionalLabel(String value, String field, int maxLength) {
    String normalized = blankToNull(value);
    if (normalized == null) {
      return null;
    }
    if (normalized.length() > maxLength) {
      throw new IllegalArgumentException(field + " 不能超过 " + maxLength + " 个字符");
    }
    for (int i = 0; i < normalized.length(); i++) {
      char ch = normalized.charAt(i);
      if (ch < 0x20 || ch == 0x7F) {
        throw new IllegalArgumentException(field + " 不能包含控制字符");
      }
    }
    return normalized;
  }

  /** MIME：必须是合法 MediaType、不超过列宽且不含控制字符（防止 CRLF 注入与 PostgreSQL 超长 500）。 */
  private static String validateMime(String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("MIME 类型不能为空");
    }
    String normalized = value.trim();
    if (normalized.length() > MAX_MIME_LENGTH) {
      throw new IllegalArgumentException("MIME 类型不能超过 " + MAX_MIME_LENGTH + " 个字符");
    }
    for (int i = 0; i < normalized.length(); i++) {
      char ch = normalized.charAt(i);
      if (ch < 0x20 || ch == 0x7F) {
        throw new IllegalArgumentException("MIME 类型不能包含控制字符");
      }
    }
    try {
      MediaType parsed = MediaType.parseMediaType(normalized);
      if (parsed.getType().isBlank() || parsed.getSubtype().isBlank()) {
        throw new IllegalArgumentException("MIME 类型非法");
      }
    } catch (org.springframework.http.InvalidMediaTypeException invalid) {
      throw new IllegalArgumentException("MIME 类型非法");
    }
    return normalized;
  }

  /**
   * 落库：先登记 034 的永久保护行，再写证据行。
   *
   * <p>两行必须成对：产物行成功而证据行失败时删掉刚写的字节（{@code artifactRegistered} 标记决定回滚范围）， 避免「对象存储里有、库里没有」的孤儿。
   */
  private TestEvidence registerEvidence(
      ProjectContext scope,
      String requestedRun,
      String buildId,
      String caseId,
      EvidenceType type,
      String mimeType,
      String evidenceId,
      String blobKey,
      ArtifactBlobStore.PutResult put) {
    String sourceRunId =
        requestedRun == null ? TestEvidence.SENTINEL_SOURCE_RUN_PREFIX + evidenceId : requestedRun;
    String registeredArtifactId = null;
    try {
      TemporaryArtifact artifact =
          artifactStore.insert(
              new TemporaryArtifact(
                  ArtifactIds.newArtifactId(),
                  CALLER_WORKSPACE_KEY,
                  ArtifactCategory.TEST_EVIDENCE,
                  blobKey,
                  sourceRunId,
                  evidenceId,
                  fallbackSessionId(scope),
                  put.sizeBytes(),
                  put.sha256(),
                  blobStore.backend() + ":" + blobKey,
                  clock.instant(),
                  null,
                  null,
                  com.qualityos.core.artifact.ArtifactStatus.ACTIVE,
                  com.qualityos.core.artifact.ArtifactObjectState.PRESENT,
                  0L,
                  null,
                  null,
                  ArtifactRetentionMode.PERMANENT),
              List.of());
      registeredArtifactId = artifact.artifactId();
      return evidenceStore.insert(
          new TestEvidence(
              evidenceId,
              registeredArtifactId,
              scope.projectId(),
              scope.env(),
              requestedRun,
              buildId,
              caseId,
              type,
              mimeType,
              put.sizeBytes(),
              put.sha256(),
              blobStore.backend(),
              blobKey,
              clock.instant()));
    } catch (RuntimeException failed) {
      // 无论失败发生在产物行之前还是证据行，都必须回滚已写 blob；产物行已提交时还要删掉该行。
      if (registeredArtifactId != null) {
        try {
          artifactStore.remove(registeredArtifactId);
        } catch (RuntimeException cleanupFailure) {
          LOG.warn("证据产物行回滚失败（留下一条孤立产物行）：artifactId={}", safe(registeredArtifactId));
        }
      }
      discardBlob(blobKey);
      throw failed;
    }
  }

  /** 按 {@code buildId} / {@code runId} / {@code caseId} 查询证据清单。 */
  @GetMapping
  public ApiResponse<List<TestEvidenceView>> query(
      @RequestParam(required = false) String buildId,
      @RequestParam(required = false) String runId,
      @RequestParam(required = false) String caseId,
      @RequestParam(required = false) Integer limit,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(httpRequest, null, null, principal, enforced)) {
      response.setHeader("Cache-Control", "no-store");
      int effective = limit == null ? TestEvidenceStore.DEFAULT_LIMIT : limit;
      if (effective < 1 || effective > MAX_LIMIT) {
        throw new IllegalArgumentException("limit 必须在 1–" + MAX_LIMIT + " 之间");
      }
      String requestedRun = blankToNull(runId);
      if (requestedRun != null) {
        requireRunAccess(principal, requestedRun);
      }
      ProjectContext scope = ProjectContextHolder.current();
      List<TestEvidence> rows =
          evidenceStore.query(
              scope.projectId(),
              scope.env(),
              blankToNull(buildId),
              requestedRun,
              blankToNull(caseId),
              effective);
      List<TestEvidenceView> views = new ArrayList<>(rows.size());
      for (TestEvidence evidence : rows) {
        views.add(TestEvidenceView.from(evidence, downloadUrlOf(evidence)));
      }
      return ApiResponse.ok(List.copyOf(views));
    }
  }

  /** 流式下载一条证据的字节（本地后端；S3 后端优先给预签名链接）。 */
  @GetMapping("/{evidenceId}/content")
  public ResponseEntity<StreamingResponseBody> download(@PathVariable String evidenceId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    TestEvidence evidence =
        evidenceStore
            .find(evidenceId)
            .orElseThrow(() -> new ResourceNotFoundException("测试证据不存在: " + evidenceId));
    if (!DefaultAccessAuthorizer.matchesProjectScope(
        principal, evidence.projectId(), evidence.env())) {
      throw new ForbiddenException("Access denied");
    }
    InputStream stream;
    try {
      stream = blobStore.get(evidence.blobKey());
    } catch (ArtifactStorageException unreadable) {
      throw new ResourceNotFoundException("测试证据内容不可用: " + evidenceId);
    }
    StreamingResponseBody body =
        output -> {
          try (InputStream input = stream) {
            input.transferTo(output);
          }
        };
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(evidence.mimeType()))
        .contentLength(evidence.sizeBytes())
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"" + encodedFileName(evidence.evidenceId()) + "\"")
        .body(body);
  }

  private void requireRunAccess(Principal principal, String runId) {
    if (runStore == null) {
      throw new ResourceNotFoundException("本部署未启用运行存储，无法按 runId 查询证据");
    }
    RunRecord record =
        runStore
            .findById(runId)
            .orElseThrow(() -> new ResourceNotFoundException("运行不存在: " + runId));
    authorizer.requireRunAccess(principal, record, RunAction.READ);
  }

  /** 证据类型：未知值 400（而不是静默当成 DEFAULT——那会让报表按错误类型归类）。 */
  private static EvidenceType requireEvidenceType(String value) {
    EvidenceType parsed = EvidenceType.parse(value);
    if (parsed == null) {
      throw new IllegalArgumentException(
          "evidenceType 必须是 SCREENSHOT / PLAYWRIGHT_TRACE / JUNIT_XML / ALLURE_ZIP / LOG_BUNDLE / DIFF_REPORT 之一");
    }
    return parsed;
  }

  /** MIME：优先用上传时带的类型，缺失或泛型时回落类型的缺省值。 */
  private static String resolveMime(MultipartFile file, EvidenceType type) {
    String declared = file.getContentType();
    if (declared == null || declared.isBlank() || GENERIC_MIME.equals(declared)) {
      return type.defaultMimeType();
    }
    return declared;
  }

  /** 对象键：{@code <projectId>/<env>/<evidenceId>}——按作用域分目录，便于运维按项目取回。 */
  private static String blobKeyOf(ProjectContext scope, String evidenceId) {
    return scope.projectId() + "/" + scope.env() + "/" + evidenceId;
  }

  /** 预签名链接；本地后端没有预签名，返回 {@code null}（客户端改走 {@code /content}）。 */
  private String downloadUrlOf(TestEvidence evidence) {
    try {
      return blobStore.presign(evidence.blobKey(), presignTtl);
    } catch (IllegalStateException unconfigured) {
      // S3 未配置好：列表照常返回，只是没有直连下载链接。
      return null;
    }
  }

  private void discardBlob(String blobKey) {
    try {
      blobStore.delete(blobKey);
    } catch (RuntimeException cleanupFailure) {
      LOG.warn("证据字节回滚失败（留下一个孤儿对象）：key={}", blobKey.replaceAll("[\r\n]", "_"));
    }
  }

  /** 证据没有会话归属：用作用域派生的稳定标识占位（查询侧不读它）。 */
  private static String fallbackSessionId(ProjectContext scope) {
    return "evidence:" + scope.projectId() + ":" + scope.env();
  }

  private static String blankToNull(String value) {
    return (value == null || value.isBlank()) ? null : value.trim();
  }

  /** 文件名只由受控标识派生，仍做一次 URL 编码以杜绝引号 / 分号注入。 */
  private static String encodedFileName(String evidenceId) {
    return URLEncoder.encode(evidenceId, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
