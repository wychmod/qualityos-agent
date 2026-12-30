package com.qualityos.web;

import com.qualityos.core.knowledge.KnowledgeBaseInUseException;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.provider.ProviderFailureException;
import com.qualityos.core.provider.ProviderNotConfiguredException;
import com.qualityos.core.sandbox.WhitelistDuplicateException;
import com.qualityos.core.sandbox.WhitelistEntryNotFoundException;
import com.qualityos.core.sandbox.WhitelistValidationException;
import com.qualityos.persona.PersonaErrorCode;
import com.qualityos.persona.PersonaException;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.error.AgentTimeoutException;
import com.qualityos.web.error.ConflictException;
import com.qualityos.web.error.ProviderUnavailableException;
import com.qualityos.web.error.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常翻译：未捕获异常一律转成统一信封（契约见 AGENTS.md §5.1）， 状态码覆盖 400 / 401 / 403 / 404 / 409 / 500 / 503 / 504。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /** Schema / 媒体 400 对外消息的字符上限：净化换行并截断，避免超长名称撑爆响应体。 */
  private static final int SCHEMA_ERROR_MAX_CHARS = 300;

  /** 401 — 未认证。 */
  @ExceptionHandler(com.qualityos.core.security.UnauthenticatedException.class)
  public ResponseEntity<ApiResponse<Void>> handleUnauthenticated(
      com.qualityos.core.security.UnauthenticatedException ex) {
    LOG.warn("Unauthenticated: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.UNAUTHORIZED, "Authentication required");
  }

  /** 403 — 已认证但无权访问。 */
  @ExceptionHandler(com.qualityos.core.security.ForbiddenException.class)
  public ResponseEntity<ApiResponse<Void>> handleForbidden(
      com.qualityos.core.security.ForbiddenException ex) {
    LOG.warn("Forbidden: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.FORBIDDEN, "Access denied");
  }

  /** 400 / 403 — PRD-Q02 项目与环境作用域校验或越权。 */
  @ExceptionHandler(com.qualityos.core.project.ProjectScopeViolationException.class)
  public ResponseEntity<ApiResponse<Void>> handleProjectScopeViolation(
      com.qualityos.core.project.ProjectScopeViolationException ex) {
    LOG.warn("Project scope violation: {}", sanitize(ex.reasonCode() + " - " + ex.getMessage()));
    HttpStatus status =
        ex.httpStatus()
                == com.qualityos.core.project.ProjectScopeViolationException.STATUS_FORBIDDEN
            ? HttpStatus.FORBIDDEN
            : HttpStatus.BAD_REQUEST;
    return error(status, sanitize(ex.getMessage()));
  }

  /**
   * 400 — 会话搜索游标失效（026）。
   *
   * <p>内部原因只进日志并净化换行；响应固定使用 {@link InvalidSessionCursorException#SAFE_CLIENT_MESSAGE}，绝不回显原始游标。
   */
  @ExceptionHandler(com.qualityos.core.session.InvalidSessionCursorException.class)
  public ResponseEntity<ApiResponse<Void>> handleInvalidSessionCursor(
      com.qualityos.core.session.InvalidSessionCursorException ex) {
    LOG.warn("Invalid session cursor: {}", sanitize(ex.getMessage()));
    return badRequest(com.qualityos.core.session.InvalidSessionCursorException.SAFE_CLIENT_MESSAGE);
  }

  /** 400 — 上下文预算不足（019）：必需输入 + 预留输出超过模型窗口，message 点名超限来源。 */
  @ExceptionHandler(com.qualityos.core.prompt.BudgetExceededException.class)
  public ResponseEntity<ApiResponse<Void>> handleBudgetExceeded(
      com.qualityos.core.prompt.BudgetExceededException ex) {
    LOG.warn("Context budget exceeded: {}", sanitize(ex.getMessage()));
    return badRequest(ex.getMessage());
  }

  /**
   * 400 — 系统消息规则文件超过单文件字节上限（046）：本次规则组装已停止，零次模型调用。
   *
   * <p>message 由异常自带（固定句式 + 相对路径 + 上限字节数），不含调用方自由输入，可安全回显。
   */
  @ExceptionHandler(com.qualityos.core.context.ContextRuleFileTooLargeException.class)
  public ResponseEntity<ApiResponse<Void>> handleRuleFileTooLarge(
      com.qualityos.core.context.ContextRuleFileTooLargeException ex) {
    LOG.warn("Context rule file too large: {}", sanitize(ex.getMessage()));
    return badRequest(ex.getMessage());
  }

  /**
   * 400 — 调用方给出的 JSON Schema 非法（068）：未知内置名、语法错误、外部 {@code $ref}、超 64 KiB、 非 Draft 2020-12
   * 方言，全部在受理阶段拒绝，{@code llm_calls} 增量为 0。
   *
   * <p>异常文本只含固定原因与（受长度上限保护的）Schema 名，不回显 Schema 原文，也不含调用方自由输入。
   */
  @ExceptionHandler(com.qualityos.core.schema.InvalidSchemaException.class)
  public ResponseEntity<ApiResponse<Void>> handleInvalidSchema(
      com.qualityos.core.schema.InvalidSchemaException ex) {
    // 068 加固（a90273b9）：先净化再截断，截断后不再二次处理，避免把 CRLF 留在边界处。
    String message = sanitize(truncate(ex.getMessage(), SCHEMA_ERROR_MAX_CHARS));
    LOG.warn("Invalid output schema: {}", message);
    return badRequest(message);
  }

  /**
   * 400 / 404 — PRD-Q04 媒体校验失败：MIME 非白名单 / Magic Bytes 不符 / 超体积 / 超张数 / 标识非法 / 读不到 → 400；
   * 附件不存在（{@code NOT_FOUND}）按契约 §2 返回 404。
   *
   * <p>消息由 {@code MediaValidationException} 构造，只含受控标识与上限数字，不含调用方原文或二进制片段。
   */
  @ExceptionHandler(com.qualityos.core.media.MediaValidationException.class)
  public ResponseEntity<ApiResponse<Void>> handleMediaValidation(
      com.qualityos.core.media.MediaValidationException ex) {
    // 与 068 反序列化 / Schema 错误同口径：净化换行并截断，绝不把超长或带换行的内容反射进响应体。
    String message =
        sanitize(truncate(ex.reason() + " - " + ex.getMessage(), SCHEMA_ERROR_MAX_CHARS));
    if (ex.reason() == com.qualityos.core.media.MediaValidationException.Reason.NOT_FOUND) {
      LOG.warn("Media not found: {}", message);
      return error(HttpStatus.NOT_FOUND, message);
    }
    LOG.warn("Media rejected: {}", message);
    return badRequest(message);
  }

  /** 400 — 所选模型不支持本次调用必需能力（020）：在发往上游前拦截，message 点名 provider / model / 能力。 */
  @ExceptionHandler(com.qualityos.core.provider.ModelCapabilityViolationException.class)
  public ResponseEntity<ApiResponse<Void>> handleCapabilityViolation(
      com.qualityos.core.provider.ModelCapabilityViolationException ex) {
    LOG.warn("Model capability violation: {}", sanitize(ex.getMessage()));
    return badRequest(ex.getMessage());
  }

  /** 062 — 人格库的稳定原因码：400 / 403 / 404 / 409 / 500。 */
  @ExceptionHandler(PersonaException.class)
  public ResponseEntity<ApiResponse<Void>> handlePersona(PersonaException ex) {
    String code = ex.code().name();
    LOG.warn("Persona request rejected: code={} reason={}", code, sanitize(ex.getMessage()));
    String message = sanitize(ex.getMessage());
    if (message.isBlank()) {
      message = code;
    }
    return error(personaStatus(ex.code()), code + ": " + message);
  }

  /** 063 — 知识库稳定原因码：400 / 404 / 409 / 503。 */
  @ExceptionHandler(KnowledgeException.class)
  public ResponseEntity<ApiResponse<Void>> handleKnowledge(KnowledgeException ex) {
    String code = ex.code().name();
    LOG.warn("Knowledge request rejected: code={} reason={}", code, sanitize(ex.getMessage()));
    String message = sanitize(ex.getMessage());
    if (message.isBlank()) {
      message = code;
    }
    return error(knowledgeStatus(ex.code()), code + ": " + message);
  }

  /** 063 — 删除仍被 Agent 引用的知识库：data 固定包含 boundAgents。 */
  @ExceptionHandler(KnowledgeBaseInUseException.class)
  public ResponseEntity<ApiResponse<java.util.Map<String, Object>>> handleKnowledgeInUse(
      KnowledgeBaseInUseException ex) {
    LOG.warn(
        "Knowledge base in use: kbId={} agents={}", sanitize(ex.kbId()), ex.boundAgents().size());
    java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
    data.put("errorCode", KnowledgeErrorCode.KNOWLEDGE_BASE_IN_USE.name());
    data.put("kbId", ex.kbId());
    data.put("boundAgents", ex.boundAgents());
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .contentType(MediaType.APPLICATION_JSON)
        .body(ApiResponse.error(409, "KNOWLEDGE_BASE_IN_USE: 知识库仍被 Agent 引用", data));
  }

  /** 400 — 业务层可归因于请求的参数错误（缺参、格式非法、超长、provider 未注册等）。 */
  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<ApiResponse<Void>> handleBadRequest(IllegalArgumentException ex) {
    LOG.warn("Bad request: {}", sanitize(ex.getMessage()));
    return badRequest(ex.getMessage());
  }

  /** 400 — MVC 层客户端错误：请求体缺失 / JSON 语法错、缺必填参数、参数类型不匹配、Bean Validation 失败。 */
  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MissingServletRequestParameterException.class,
    MethodArgumentTypeMismatchException.class,
    MethodArgumentNotValidException.class
  })
  public ResponseEntity<ApiResponse<Void>> handleClientError(Exception ex) {
    LOG.warn("Client error: {}", sanitize(ex.getMessage()));
    return badRequest(readableClientMessage(ex));
  }

  /** 404 — 请求路径没有任何 handler / 静态资源可匹配。 */
  @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
  public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception ex) {
    LOG.warn("Not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, "Resource not found");
  }

  /**
   * 404 — 路径命中了其他 HTTP 方法，但没有当前方法的 handler。
   *
   * <p>核心阶段状态码不含 405。不单独处理时，这条异常会掉进兜底 {@code Exception} handler，对外变成 500。例如 {@code GET
   * /api/v2/schedules/{id}} 只有 PUT，GET 应与「无此路由」一样返回 404。
   */
  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
      HttpRequestMethodNotSupportedException ex) {
    LOG.warn("Method not supported: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, "Resource not found");
  }

  /** 404 — 领域资源（会话、Agent 等）不存在，message 点名资源。 */
  @ExceptionHandler(ResourceNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleResourceNotFound(ResourceNotFoundException ex) {
    LOG.warn("Resource not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 400 — 工作流图校验失败。文本是固定原因，先去掉换行再回显。 */
  @ExceptionHandler(com.qualityos.core.workflow.WorkflowValidationException.class)
  public ResponseEntity<ApiResponse<Void>> handleWorkflowValidation(
      com.qualityos.core.workflow.WorkflowValidationException ex) {
    String message = sanitize(ex.getMessage());
    LOG.warn("Workflow rejected: {}", message);
    return badRequest(message);
  }

  /** 404 — 工作流定义或运行不存在。 */
  @ExceptionHandler(com.qualityos.core.workflow.WorkflowNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleWorkflowNotFound(
      com.qualityos.core.workflow.WorkflowNotFoundException ex) {
    String message = sanitize(ex.getMessage());
    LOG.warn("Workflow not found: {}", message);
    return error(HttpStatus.NOT_FOUND, message);
  }

  /** 404 — 评测集或评测运行不存在。 */
  @ExceptionHandler(com.qualityos.core.eval.EvalNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleEvalNotFound(
      com.qualityos.core.eval.EvalNotFoundException ex) {
    String message = sanitize(ex.getMessage());
    LOG.warn("Eval not found: {}", message);
    return error(HttpStatus.NOT_FOUND, message);
  }

  /** 404 — 试跑目标不存在（030）：授权先于目标查找，错误文本固定为安全摘要。 */
  @ExceptionHandler(com.qualityos.core.preflight.PreflightTargetNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handlePreflightTargetNotFound(
      com.qualityos.core.preflight.PreflightTargetNotFoundException ex) {
    LOG.warn("Preflight target not found: profile={}", sanitize(ex.profileName()));
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 404 — 会话不存在或不可通过普通路由访问（试跑临时会话，030）。固定话术，不泄露会话是否存在。 */
  @ExceptionHandler(com.qualityos.core.session.SessionNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleSessionNotFound(
      com.qualityos.core.session.SessionNotFoundException ex) {
    LOG.warn("Session not available via normal route");
    return error(
        HttpStatus.NOT_FOUND, com.qualityos.core.session.SessionNotFoundException.SAFE_MESSAGE);
  }

  /**
   * 400 — Sandbox 白名单值校验失败。
   *
   * <p>单独一个 handler 而不是复用上面的 {@code IllegalArgumentException}：领域异常的 message 由服务层逐条构造、**不含调用方输入**，
   * 而通用 400 会原样回显 {@code ex.getMessage()}。两者共用一条路径时，一旦有人在 message 里拼进用户输入，就会直接反射到响应体。
   */
  @ExceptionHandler(WhitelistValidationException.class)
  public ResponseEntity<ApiResponse<Void>> handleWhitelistValidation(
      WhitelistValidationException ex) {
    LOG.warn("Whitelist validation failed: {}", sanitize(ex.getMessage()));
    return badRequest(ex.getMessage());
  }

  /** 404 — Sandbox 白名单条目不存在。 */
  @ExceptionHandler(WhitelistEntryNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleWhitelistEntryNotFound(
      WhitelistEntryNotFoundException ex) {
    LOG.warn("Whitelist entry not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 409 — Sandbox 白名单条重复。 */
  @ExceptionHandler(WhitelistDuplicateException.class)
  public ResponseEntity<ApiResponse<Void>> handleWhitelistDuplicate(
      WhitelistDuplicateException ex) {
    LOG.warn("Whitelist duplicate: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 404 — 临时产物或清理批次不在当前工作区（034）。 */
  @ExceptionHandler(com.qualityos.core.artifact.ArtifactNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleArtifactNotFound(
      com.qualityos.core.artifact.ArtifactNotFoundException ex) {
    LOG.warn("Artifact not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 503 — 清理执行器暂不可用（034）：批次已撤销、幂等键未预留，可用同一键重试。 */
  @ExceptionHandler(com.qualityos.core.artifact.ArtifactQueueUnavailableException.class)
  public ResponseEntity<ApiResponse<Void>> handleArtifactQueueUnavailable(
      com.qualityos.core.artifact.ArtifactQueueUnavailableException ex) {
    LOG.warn("Artifact cleanup queue unavailable: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
  }

  /** 409 — 同幂等键改选清理范围或存储键重复登记（034）。 */
  @ExceptionHandler(com.qualityos.core.artifact.ArtifactConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleArtifactConflict(
      com.qualityos.core.artifact.ArtifactConflictException ex) {
    LOG.warn("Artifact conflict: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 404 — 受控子工单不存在（023）。message 固定话术，不回显调用方输入。 */
  @ExceptionHandler(com.qualityos.core.delegation.WorkOrderNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleWorkOrderNotFound(
      com.qualityos.core.delegation.WorkOrderNotFoundException ex) {
    LOG.warn("Work order not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 404 — 运行不存在（025 变更查询 / 预览 / 回退按 runId 定位）。 */
  @ExceptionHandler(com.qualityos.core.run.RunNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleRunNotFound(
      com.qualityos.core.run.RunNotFoundException ex) {
    LOG.warn("Run not found: runId={}", sanitize(ex.runId()));
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 409 — 文件已读版本与当前磁盘不匹配，或新建目标已被并发创建（025）。message 固定话术，不含文件内容。 */
  @ExceptionHandler(com.qualityos.core.filechange.FileVersionConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleFileVersionConflict(
      com.qualityos.core.filechange.FileVersionConflictException ex) {
    LOG.warn(
        "File version conflict: expected={} actual={}",
        sanitize(ex.expectedHash()),
        sanitize(ex.actualHash()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 409 — 目标所在文件系统或共享路径无法提供受并发保护的提交（025，fail-closed）。 */
  @ExceptionHandler(com.qualityos.core.filechange.UnprotectedFilesystemException.class)
  public ResponseEntity<ApiResponse<Void>> handleUnprotectedFilesystem(
      com.qualityos.core.filechange.UnprotectedFilesystemException ex) {
    LOG.warn("Unprotected filesystem: reason={}", sanitize(ex.reasonCode()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 409 — 022 批准后的实际目标、基准版本或 diff 已变化，原批准失效（025）。 */
  @ExceptionHandler(com.qualityos.core.filechange.ApprovalTargetMismatchException.class)
  public ResponseEntity<ApiResponse<Void>> handleApprovalTargetMismatch(
      com.qualityos.core.filechange.ApprovalTargetMismatchException ex) {
    LOG.warn(
        "Approval target mismatch: interactionId={} reason={}",
        sanitize(ex.interactionId()),
        sanitize(ex.reasonCode()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 409 — 任务工作区标识或根目录已被其他活动配置占用（025）。 */
  @ExceptionHandler(com.qualityos.core.filechange.WorkspaceConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleWorkspaceConflict(
      com.qualityos.core.filechange.WorkspaceConflictException ex) {
    LOG.warn("Task workspace conflict: workspaceId={}", sanitize(ex.workspaceId()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /**
   * 409 — 任务工作区存在活动引用或未提交改动，拒绝无确认清理（025）。
   *
   * <p>{@code data} 带阻断明细（引用 ID / 脏文件清单 / 未合入提交数），零删除。
   */
  @ExceptionHandler(com.qualityos.core.filechange.WorkspaceCleanupBlockedException.class)
  public ResponseEntity<ApiResponse<com.qualityos.core.filechange.WorkspaceCleanupResult>>
      handleWorkspaceCleanupBlocked(
          com.qualityos.core.filechange.WorkspaceCleanupBlockedException ex) {
    LOG.warn(
        "Task workspace cleanup blocked: workspaceId={} reason={}",
        sanitize(ex.workspaceId()),
        sanitize(ex.reasonCode()));
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .contentType(MediaType.APPLICATION_JSON)
        .body(ApiResponse.error(409, ex.getMessage(), ex.result()));
  }

  /** 403 — 文件或目录访问试图越出当前活动任务工作区边界（025）。 */
  @ExceptionHandler(com.qualityos.core.filechange.TaskWorkspaceBoundaryException.class)
  public ResponseEntity<ApiResponse<Void>> handleTaskWorkspaceBoundary(
      com.qualityos.core.filechange.TaskWorkspaceBoundaryException ex) {
    LOG.warn("Task workspace boundary violation: workspaceId={}", sanitize(ex.workspaceId()));
    return error(HttpStatus.FORBIDDEN, ex.getMessage());
  }

  /**
   * 409 / 429 — 委派被拒（023）：幂等键参数冲突、深度超限、越权目标 → 409；配额与并发槽位不足 → 429。
   *
   * <p>message 由服务层按原因码构造，不含调用方输入。
   */
  @ExceptionHandler(com.qualityos.core.delegation.DelegationConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleDelegationConflict(
      com.qualityos.core.delegation.DelegationConflictException ex) {
    LOG.warn(
        "Delegation rejected: reason={} {}",
        sanitize(String.valueOf(ex.reason())),
        sanitize(ex.getMessage()));
    boolean throttled =
        ex.reason() == com.qualityos.core.delegation.DelegationRejectionReason.QUOTA_EXCEEDED
            || ex.reason()
                == com.qualityos.core.delegation.DelegationRejectionReason
                    .CONCURRENCY_LIMIT_EXCEEDED;
    return error(throttled ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.CONFLICT, ex.getMessage());
  }

  /**
   * 429 — PRD-Q05：异步并发槽位已满，带 {@code Retry-After}。
   *
   * <p><b>{@code Retry-After} 必须显式写</b>：不写的话调用方只能盲目重试，正是「CI 风暴把节点打垮」的成因。
   * 幂等重放在取槽位<b>之前</b>就已经返回，所以这条 429 只可能出现在「全新运行」上。
   */
  @ExceptionHandler(com.qualityos.core.run.AsyncRunThrottledException.class)
  public ResponseEntity<ApiResponse<Void>> handleAsyncThrottled(
      com.qualityos.core.run.AsyncRunThrottledException ex) {
    LOG.warn(
        "Async run throttled: scope={} retryAfter={}s",
        sanitize(ex.scope()),
        Integer.toString(ex.retryAfterSeconds()));
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.RETRY_AFTER, Integer.toString(ex.retryAfterSeconds()))
        .body(ApiResponse.error(429, ex.getMessage()));
  }

  /**
   * 403 — PRD-Q05：回调地址被沙箱拒绝（受理期）。
   *
   * <p>消息固定为安全话术，<b>不回显域名</b>：回显等于帮调用方探测白名单里有谁。投递期的同一条拒绝落 {@code FAILED_SANDBOX} 而不是 HTTP 响应。
   */
  @ExceptionHandler(com.qualityos.core.webhook.WebhookSandboxDeniedException.class)
  public ResponseEntity<ApiResponse<Void>> handleWebhookSandboxDenied(
      com.qualityos.core.webhook.WebhookSandboxDeniedException ex) {
    LOG.warn("Webhook URL denied: reason={}", sanitize(ex.getMessage()));
    return error(HttpStatus.FORBIDDEN, "回调地址不在允许连接范围（域名白名单）");
  }

  /** 409 — 022：会话已有等待人工输入的运行，禁止并发新消息。 */
  @ExceptionHandler(com.qualityos.core.interaction.SessionBusyException.class)
  public ResponseEntity<ApiResponse<Void>> handleSessionBusy(
      com.qualityos.core.interaction.SessionBusyException ex) {
    LOG.warn("Session busy: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 409 — 022：交互请求已被不同决定、已过期或已取消。 */
  @ExceptionHandler(com.qualityos.core.interaction.InteractionConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleInteractionConflict(
      com.qualityos.core.interaction.InteractionConflictException ex) {
    LOG.warn(
        "Interaction conflict: {} ({})", sanitize(ex.getMessage()), sanitize(ex.conflictCode()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 404 — 022：交互请求不存在。 */
  @ExceptionHandler(com.qualityos.core.interaction.InteractionNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleInteractionNotFound(
      com.qualityos.core.interaction.InteractionNotFoundException ex) {
    LOG.warn("Interaction not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, "交互请求不存在");
  }

  /** 404 — 022：交互请求关联的运行不存在。 */
  @ExceptionHandler(
      com.qualityos.core.interaction.DefaultInteractionServiceImpl.MissingRunException.class)
  public ResponseEntity<ApiResponse<Void>> handleInteractionRunMissing(
      com.qualityos.core.interaction.DefaultInteractionServiceImpl.MissingRunException ex) {
    LOG.warn("Interaction run not found: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.NOT_FOUND, "运行不存在");
  }

  /** 404 — 记忆候选不存在或不属于目标 Agent（027）。message 为固定话术。 */
  @ExceptionHandler(com.qualityos.core.memory.MemoryCandidateNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleMemoryCandidateNotFound(
      com.qualityos.core.memory.MemoryCandidateNotFoundException ex) {
    LOG.warn("Memory candidate not found");
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 404 — 长期记忆条目不存在或不属于目标 Agent（027）。message 为固定话术。 */
  @ExceptionHandler(com.qualityos.core.memory.MemoryEntryNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleMemoryEntryNotFound(
      com.qualityos.core.memory.MemoryEntryNotFoundException ex) {
    LOG.warn("Memory entry not found");
    return error(HttpStatus.NOT_FOUND, ex.getMessage());
  }

  /** 409 — 候选状态不允许本次操作（027）：已拒绝 / 已过期 / 正在写入 / 已以其它 scope 批准。 */
  @ExceptionHandler(com.qualityos.core.memory.MemoryCandidateConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleMemoryCandidateConflict(
      com.qualityos.core.memory.MemoryCandidateConflictException ex) {
    LOG.warn(
        "Memory candidate conflict: reason={} message={}",
        sanitize(ex.reasonCode()),
        sanitize(ex.getMessage()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 503 — 提交前确证长期记忆后端不可达（027）：状态已安全回退，调用方可重试。 */
  @ExceptionHandler(com.qualityos.core.memory.MemoryBackendUnavailableException.class)
  public ResponseEntity<ApiResponse<Void>> handleMemoryBackendUnavailable(
      com.qualityos.core.memory.MemoryBackendUnavailableException ex) {
    LOG.error("Memory backend unavailable: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
  }

  /** 400 — Skill 包校验失败（028）：message 含首个原因码，data 为结构化校验报告（仅问题码与相对路径）。 */
  @ExceptionHandler(com.qualityos.core.skill.SkillValidationException.class)
  public ResponseEntity<ApiResponse<com.qualityos.core.skill.SkillValidationReport>>
      handleSkillValidation(com.qualityos.core.skill.SkillValidationException ex) {
    LOG.warn("Skill validation failed: {}", sanitize(ex.getMessage()));
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_JSON)
        .body(ApiResponse.error(400, ex.getMessage(), ex.report()));
  }

  /** 409 — 同名同版本重复导入（028）。 */
  @ExceptionHandler(com.qualityos.core.skill.SkillDuplicateVersionException.class)
  public ResponseEntity<ApiResponse<Void>> handleSkillDuplicate(
      com.qualityos.core.skill.SkillDuplicateVersionException ex) {
    LOG.warn("Skill duplicate version: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 404 — Skill 未登记（028）。message 固定话术，不回显调用方输入。 */
  @ExceptionHandler(com.qualityos.core.skill.SkillNotFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleSkillNotFound(
      com.qualityos.core.skill.SkillNotFoundException ex) {
    LOG.warn("Skill not found");
    return error(HttpStatus.NOT_FOUND, "Skill 不存在");
  }

  /** 409 — 删除仍被引用的 Skill（028）：data 含受影响 Agent 列表。 */
  @ExceptionHandler(com.qualityos.core.skill.SkillInUseException.class)
  public ResponseEntity<ApiResponse<java.util.Map<String, Object>>> handleSkillInUse(
      com.qualityos.core.skill.SkillInUseException ex) {
    LOG.warn("Skill in use: {}", sanitize(ex.getMessage()));
    java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
    data.put("skillName", ex.skillName());
    data.put("boundAgents", ex.boundAgents());
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .contentType(MediaType.APPLICATION_JSON)
        .body(ApiResponse.error(409, ex.getMessage(), data));
  }

  /** 403 — 动作未通过沙箱白名单（028 管理端点保存 MCP URL 时的域名预检）。message 固定安全说明，不反射输入。 */
  @ExceptionHandler(com.qualityos.tool.sandbox.SandboxViolationException.class)
  public ResponseEntity<ApiResponse<Void>> handleSandboxViolation(
      com.qualityos.tool.sandbox.SandboxViolationException ex) {
    LOG.warn("Sandbox violation: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.FORBIDDEN, "目标不在允许连接范围（域名白名单）");
  }

  /** 413 — 上传体超过 {@code spring.servlet.multipart.*} 上限（028 Skill zip 导入）。 */
  @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
  public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(
      org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
    LOG.warn("Upload too large");
    return error(HttpStatus.PAYLOAD_TOO_LARGE, "上传内容超过体积上限");
  }

  /** 409 — 定位冲突：同一名称匹配多个实体等。 */
  @ExceptionHandler(ConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleConflict(ConflictException ex) {
    LOG.warn("Conflict: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 409 — 031：诊断读取期间 Profile 反复换代，调用方可手动重试重新观测。 */
  @ExceptionHandler(com.qualityos.core.diagnostics.DiagnosticsSnapshotConflictException.class)
  public ResponseEntity<ApiResponse<Void>> handleDiagnosticsSnapshotConflict(
      com.qualityos.core.diagnostics.DiagnosticsSnapshotConflictException ex) {
    LOG.warn("Agent diagnostics snapshot conflict");
    return error(HttpStatus.CONFLICT, ex.getMessage());
  }

  /** 503 — 模型提供方故障（核心阶段不做 fallback，直接暴露）。 */
  @ExceptionHandler(ProviderUnavailableException.class)
  public ResponseEntity<ApiResponse<Void>> handleProviderUnavailable(
      ProviderUnavailableException ex) {
    LOG.error("Provider unavailable: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
  }

  /**
   * 503 — 真实的提供方调用失败（26 节 {@link ProviderFailureException}）。
   *
   * <p>与上面的 {@link ProviderUnavailableException} 分开：那个类型的 message 由 Web 层自己构造、可安全回显；这个类型来自 provider
   * 实现，message 可能含连接串 / 上游响应体，只进日志，对外固定通用话术。
   */
  @ExceptionHandler(ProviderFailureException.class)
  public ResponseEntity<ApiResponse<Void>> handleProviderFailure(ProviderFailureException ex) {
    LOG.error("Provider call failed", ex);
    return error(HttpStatus.SERVICE_UNAVAILABLE, "模型提供方调用失败");
  }

  /**
   * 503 — 032：模型故障恢复明确中止（等待超预算、鉴权/配额、压缩无进展、残缺工具调用等）。
   *
   * <p>恢复原因码只进日志；对外与 {@link ProviderFailureException} 保持同一固定话术，不回显上游内部细节。
   */
  @ExceptionHandler(com.qualityos.core.recovery.ProviderRecoveryAbortException.class)
  public ResponseEntity<ApiResponse<Void>> handleProviderRecoveryAbort(
      com.qualityos.core.recovery.ProviderRecoveryAbortException ex) {
    LOG.error(
        "Provider recovery aborted: category={} reason={}",
        sanitize(String.valueOf(ex.failureCategory())),
        sanitize(String.valueOf(ex.reasonCode())));
    return error(HttpStatus.SERVICE_UNAVAILABLE, "模型提供方调用失败");
  }

  /** 503 — 能力未配置（第 30 节：生成 Agent 用的 model 未设置）。message 由系统构造、可安全回显。 */
  @ExceptionHandler(ProviderNotConfiguredException.class)
  public ResponseEntity<ApiResponse<Void>> handleProviderNotConfigured(
      ProviderNotConfiguredException ex) {
    LOG.warn("Provider not configured: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
  }

  /** 504 — Agent 调用超过 60 秒上限。 */
  @ExceptionHandler(AgentTimeoutException.class)
  public ResponseEntity<ApiResponse<Void>> handleTimeout(AgentTimeoutException ex) {
    LOG.error("Agent call timed out: {}", sanitize(ex.getMessage()));
    return error(HttpStatus.GATEWAY_TIMEOUT, ex.getMessage());
  }

  /** 500 — 兜底：内部细节只进日志，不出响应。 */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiResponse<Void>> handleInternalError(Exception ex) {
    LOG.error("Unhandled exception", ex);
    return error(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");
  }

  private static ResponseEntity<ApiResponse<Void>> badRequest(String message) {
    return error(
        HttpStatus.BAD_REQUEST, message == null || message.isBlank() ? "Bad request" : message);
  }

  private static HttpStatus personaStatus(PersonaErrorCode code) {
    if (code == PersonaErrorCode.PERSONA_IO_ERROR) {
      return HttpStatus.INTERNAL_SERVER_ERROR;
    }
    if (code == PersonaErrorCode.PERSONA_NOT_FOUND) {
      return HttpStatus.NOT_FOUND;
    }
    if (code == PersonaErrorCode.CUSTOM_WRITE_DISABLED) {
      return HttpStatus.FORBIDDEN;
    }
    if (code == PersonaErrorCode.BUILTIN_READONLY
        || code == PersonaErrorCode.PERSONA_ID_CONFLICT
        || code == PersonaErrorCode.AGENT_ALREADY_EXISTS) {
      return HttpStatus.CONFLICT;
    }
    return HttpStatus.BAD_REQUEST;
  }

  /**
   * 错误响应固定在 {@code application/json} 上写入。
   *
   * <p><b>为什么必须显式声明 Content-Type</b>：{@code @ExceptionHandler} 的返回值最终由 MVC 的内容协商决定
   * Content-Type。调用方只声明 {@code Accept: text/event-stream}（SSE 端点的正常用法）时，协商找不到可产出的 {@code
   * text/event-stream} 媒体类型，会抛 {@code HttpMediaTypeNotAcceptableException}，最终变成 500 空体—— 握手前的
   * 400/401/403/404 全部丢失。显式写 {@code application/json} 让错误信封与 Accept 无关。
   */
  private static ResponseEntity<ApiResponse<Void>> error(HttpStatus status, String message) {
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(ApiResponse.error(status.value(), message));
  }

  private static HttpStatus knowledgeStatus(KnowledgeErrorCode code) {
    return switch (code) {
      case KNOWLEDGE_BASE_NOT_FOUND, DOCUMENT_NOT_FOUND -> HttpStatus.NOT_FOUND;
      case KNOWLEDGE_BASE_NAME_CONFLICT,
              KNOWLEDGE_BASE_IN_USE,
              INDEX_NOT_READY,
              INDEX_BUILD_FAILED ->
          HttpStatus.CONFLICT;
      case EMBEDDING_NOT_CONFIGURED, EMBEDDING_UNAVAILABLE, SEARCH_FAILED ->
          HttpStatus.SERVICE_UNAVAILABLE;
      default -> HttpStatus.BAD_REQUEST;
    };
  }

  private static String readableClientMessage(Exception ex) {
    if (ex instanceof MethodArgumentNotValidException validEx) {
      FieldError fieldError = validEx.getBindingResult().getFieldError();
      return fieldError == null
          ? "Bad request"
          : fieldError.getField() + ": " + fieldError.getDefaultMessage();
    }
    String message = ex.getMessage();
    return message == null || message.isBlank() ? "Bad request" : message;
  }

  /** 先截断再净化：超长名称不得撑爆 400 响应体（净化必须紧贴日志调用，findsecbugs 才认）。 */
  private static String truncate(String value, int maxChars) {
    if (value == null) {
      return "";
    }
    return value.length() > maxChars ? value.substring(0, maxChars) + "…" : value;
  }

  private static String sanitize(String value) {
    if (value == null) {
      return "";
    }
    // findsecbugs 的 CRLF 注入规则只认可 String.replaceAll 形态的净化，勿改用 Pattern/Matcher
    return value.replaceAll("[\r\n]", "_");
  }
}
