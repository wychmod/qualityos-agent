package com.qualityos.provider;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.provider.ChatMessage;
import com.qualityos.core.provider.FinishReason;
import com.qualityos.core.provider.LlmCallAuditEntry;
import com.qualityos.core.provider.LlmCallAuditor;
import com.qualityos.core.provider.ModelCapability;
import com.qualityos.core.provider.ModelCapabilityRegistry;
import com.qualityos.core.provider.ModelCapabilityViolationException;
import com.qualityos.core.provider.ProviderFailureException;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.StreamDeltaConsumer;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.recovery.ClassifiedProviderFailure;
import com.qualityos.core.recovery.FailureCategory;
import com.qualityos.core.recovery.ProviderAttemptContext;
import com.qualityos.core.recovery.ProviderErrorClassifier;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunCancelledException;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunTimedOutException;
import com.qualityos.core.security.SensitiveDataSanitizer;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;

/**
 * ProviderService 的 Spring AI 实现：显式路由 → 工具翻译（只翻译不执行）→ 单次调用 → 审计（成败两态）→ 原样返回。
 *
 * <p>审计编排：失败路径先落 {@code success=false} 再抛异常（审计写失败不遮蔽原异常，addSuppressed）； 成功路径
 * fail-open（审计写失败仅记日志，不改变业务结果）。
 *
 * <p>26 节起，模型调用失败统一包装为 core 的 {@link ProviderFailureException}：Web 层据此映射 503，同时保留原异常作为 {@code
 * cause} 供日志排查；对外的通用话术由 Web 层决定，本层不假定。
 */
public class SpringAiProviderServiceImpl implements ProviderService {

  private static final Logger LOG = LoggerFactory.getLogger(SpringAiProviderServiceImpl.class);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int HTTP_ERROR_STATUS = 400;
  private static final String JSON_PROMPT_TOKENS = "prompt_tokens";
  private static final String JSON_COMPLETION_TOKENS = "completion_tokens";
  private static final String JSON_TOTAL_TOKENS = "total_tokens";
  private static final String JSON_PROMPT_TOKENS_DETAILS = "prompt_tokens_details";
  private static final String JSON_CACHED_TOKENS = "cached_tokens";
  private static final String JSON_CACHE_CREATION_INPUT_TOKENS = "cache_creation_input_tokens";
  private static final int HTTP_ERROR_BODY_LIMIT = 4096;
  private static final String STRUCTURED_OUTPUT_FALLBACK_NAME = "structured_output";
  private static final int RESPONSE_FORMAT_NAME_MAX_LENGTH = 64;

  private final Map<String, ChatModel> models;
  private final ProvidersProperties properties;
  private final ToolSchemaAdapter toolSchemaAdapter;
  private final LlmCallAuditor auditor;
  private final ModelCapabilityRegistry capabilityRegistry;
  private final ProviderErrorClassifier errorClassifier;
  private final ToolCallCompletenessValidator completenessValidator =
      new ToolCallCompletenessValidator();

  /** PRD-Q04：含图用户消息按需从 {@link MediaStore} 读字节；null 时降级为占位文本。 */
  private final com.qualityos.core.media.MediaStore mediaStore;

  private final SpringAiMessageMapper messageMapper;

  public SpringAiProviderServiceImpl(
      Map<String, ChatModel> models,
      ProvidersProperties properties,
      ToolSchemaAdapter toolSchemaAdapter,
      LlmCallAuditor auditor) {
    this(
        models,
        properties,
        toolSchemaAdapter,
        auditor,
        new ConfiguredModelCapabilityRegistry(properties));
  }

  public SpringAiProviderServiceImpl(
      Map<String, ChatModel> models,
      ProvidersProperties properties,
      ToolSchemaAdapter toolSchemaAdapter,
      LlmCallAuditor auditor,
      ModelCapabilityRegistry capabilityRegistry) {
    this(models, properties, toolSchemaAdapter, auditor, capabilityRegistry, null);
  }

  public SpringAiProviderServiceImpl(
      Map<String, ChatModel> models,
      ProvidersProperties properties,
      ToolSchemaAdapter toolSchemaAdapter,
      LlmCallAuditor auditor,
      ModelCapabilityRegistry capabilityRegistry,
      ProviderErrorClassifier errorClassifier) {
    this(models, properties, toolSchemaAdapter, auditor, capabilityRegistry, errorClassifier, null);
  }

  /**
   * PRD-Q04 完整装配：额外注入受管媒体读取口，供同步 / 流式两条链路按需取图。
   *
   * @param mediaStore 受管媒体存储；null 时含图消息降级为占位文本（轻量单测与无媒体装配）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：MediaStore 是注入的受管媒体读取口（本类只调用 find/readBytes，不修改、不返回它，也无暴露它的 getter）；"
              + "依赖注入本就必须持有协作者引用。撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public SpringAiProviderServiceImpl(
      Map<String, ChatModel> models,
      ProvidersProperties properties,
      ToolSchemaAdapter toolSchemaAdapter,
      LlmCallAuditor auditor,
      ModelCapabilityRegistry capabilityRegistry,
      ProviderErrorClassifier errorClassifier,
      com.qualityos.core.media.MediaStore mediaStore) {
    this.models = Map.copyOf(models);
    this.properties = properties;
    this.toolSchemaAdapter = toolSchemaAdapter;
    this.auditor = auditor;
    this.capabilityRegistry = capabilityRegistry;
    this.errorClassifier =
        errorClassifier != null
            ? errorClassifier
            : new SpringAiProviderErrorClassifier(
                properties, new SensitiveDataSanitizer(List.of()), Clock.systemUTC());
    this.mediaStore = mediaStore;
    this.messageMapper = new SpringAiMessageMapper(mediaStore);
  }

  @Override
  public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
    Profile.ProviderRef ref = profile.provider();
    ChatModel model = models.get(ref.name());
    if (model == null) {
      throw new ProviderNotFoundException(ref.name());
    }

    requireCapability(ref, request);
    long startedAtNanos = System.nanoTime();
    List<ToolCallback> tools = toolSchemaAdapter.toSpringAiTools(request.availableTools());
    ChatOptions options = buildOptions(ref, tools, false, request.outputSchema());

    ChatResponse response;
    try {
      List<Message> messages = messageMapper.toSpringAiMessages(request);
      response = model.call(new Prompt(messages, options));
    } catch (RuntimeException callError) {
      long durationMs = elapsedMs(startedAtNanos);
      ClassifiedProviderFailure classified = classifyFailure(ref, callError);
      String safeMessage = classified.safeMessage();
      try {
        recordAudit(
            sessionId,
            ref,
            null,
            FinishReason.ERROR,
            classified.category(),
            false,
            safeMessage,
            durationMs);
      } catch (RuntimeException auditError) {
        LOG.error(
            "失败路径审计写入失败：sessionId={} error={}", safe(sessionId), safe(auditError.getMessage()));
        callError.addSuppressed(auditError);
      }
      // 包装而非原样上抛：Web 层不能依赖 provider 模块，core 异常是唯一可跨模块识别的 503 信号
      throw new ProviderFailureException("模型提供方调用失败: " + safeMessage, callError, classified);
    }

    long durationMs = elapsedMs(startedAtNanos);
    Usage usage = mapUsage(response);
    FinishReason finishReason = finishReasonOf(response, null);
    return finalizeResponse(
        sessionId, ref, mapResponse(response, usage, finishReason), false, durationMs);
  }

  /** 校验工具调用完整性并分类截断；安全纯文本截断记成功审计后原样返回，残缺工具调用拒绝返回。 */
  private ProviderResponse finalizeResponse(
      String sessionId,
      Profile.ProviderRef ref,
      ProviderResponse response,
      boolean observedToolCallDeltaInStream,
      long durationMs) {
    List<ToolCallRequest> normalized =
        completenessValidator.normalize(response.toolCalls(), response.finishReason());
    ProviderResponse checked =
        new ProviderResponse(
            response.content(), normalized, response.usage(), response.finishReason());
    ClassifiedProviderFailure classified =
        errorClassifier.classifyResponse(
            ref.name(), providerType(ref.name()), checked, observedToolCallDeltaInStream);
    if (classified == null) {
      recordAudit(
          sessionId, ref, checked.usage(), checked.finishReason(), null, true, null, durationMs);
      return checked;
    }
    if (classified.safeToContinue()) {
      recordAudit(
          sessionId,
          ref,
          checked.usage(),
          checked.finishReason(),
          classified.category(),
          true,
          null,
          durationMs);
      return checked;
    }
    String safeMessage = classified.safeMessage();
    recordAudit(
        sessionId,
        ref,
        checked.usage(),
        checked.finishReason(),
        classified.category(),
        false,
        safeMessage,
        durationMs);
    throw new ProviderFailureException("模型提供方调用失败: " + safeMessage, null, classified);
  }

  private ClassifiedProviderFailure classifyFailure(Profile.ProviderRef ref, Throwable failure) {
    ClassifiedProviderFailure classified =
        errorClassifier.classifyFailure(ref.name(), providerType(ref.name()), failure);
    return classified == null
        ? new ClassifiedProviderFailure(
            FailureCategory.UNRECOVERABLE,
            null,
            null,
            null,
            false,
            null,
            false,
            com.qualityos.core.recovery.RecoveryReasonCode.UNKNOWN_ERROR,
            "未知上游错误")
        : classified;
  }

  /**
   * 首次发往上游前的能力门禁：带工具或带原生工具消息而模型不支持时、或请求含图而模型不支持视觉时，上游调用数为 0。
   *
   * <p>PRD-Q04：视觉门禁判定独立于原生工具判定——两者都不能过就都报，但视觉先判，因为「给纯文本模型发图」是最常见的误用。
   */
  private void requireCapability(Profile.ProviderRef ref, ProviderRequest request) {
    ModelCapability capability = capabilityRegistry.resolve(ref.name(), ref.model());
    if (request.hasImages() && !capability.supportsVision()) {
      throw new ModelCapabilityViolationException(
          ref.name(),
          ref.model(),
          "VISION_NOT_SUPPORTED",
          "模型 "
              + ref.model()
              + "（provider "
              + ref.name()
              + "）不支持图片输入；请在 qualityos.providers[].models 显式声明 supports-vision，"
              + "或改用支持视觉的模型 / 移除本次图片。");
    }
    if (capability.supportsNativeToolCalling()) {
      return;
    }
    boolean needsNativeTools = !request.availableTools().isEmpty();
    if (!needsNativeTools && request.hasStructuredMessages()) {
      for (ChatMessage message : request.messages()) {
        if (message.role() == ChatMessage.Role.TOOL_RESULT || !message.toolCalls().isEmpty()) {
          needsNativeTools = true;
          break;
        }
      }
    }
    if (needsNativeTools) {
      throw new ModelCapabilityViolationException(
          ref.name(),
          ref.model(),
          "nativeToolCalling",
          "模型 "
              + ref.model()
              + "（provider "
              + ref.name()
              + "）不支持原生工具调用；请在 qualityos.providers[].models 显式声明 supports-native-tool-calling，或移除本次工具请求。");
    }
  }

  @Override
  public ProviderResponse chatStream(
      String sessionId,
      Profile profile,
      ProviderRequest request,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken) {
    if (cancellationToken != null) {
      cancellationToken.throwIfCancelled();
    }
    Profile.ProviderRef ref = profile.provider();
    if (!ProvidersProperties.TYPE_OPENAI.equals(providerType(ref.name()))) {
      return ProviderService.super.chatStream(
          sessionId, profile, request, deltaConsumer, cancellationToken);
    }
    ChatModel model = models.get(ref.name());
    if (model == null) {
      throw new ProviderNotFoundException(ref.name());
    }
    if (!(model instanceof OpenAiChatModel)) {
      return ProviderService.super.chatStream(
          sessionId, profile, request, deltaConsumer, cancellationToken);
    }
    ModelCapability capability = capabilityRegistry.resolve(ref.name(), ref.model());
    if (!capability.supportsStreamingText()) {
      // 018 Edge Case：无真实增量能力的模型退回同步调用，整段交付一次，绝不拆假增量。
      return ProviderService.super.chatStream(
          sessionId, profile, request, deltaConsumer, cancellationToken);
    }
    requireCapability(ref, request);
    return streamOpenAi(sessionId, ref, request, deltaConsumer, cancellationToken);
  }

  /**
   * 用 JDK {@code HttpClient} 读上游 SSE。Spring 6.2 的 {@code JdkClientHttpConnector} 走 {@code
   * BodyHandlers.ofPublisher()}，对分块 SSE 会在第一段之后报 chunked EOF，所以这里不经过 {@code model.stream}。
   */
  private ProviderResponse streamOpenAi(
      String sessionId,
      Profile.ProviderRef ref,
      ProviderRequest request,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken) {
    long startedAtNanos = System.nanoTime();
    HttpResponse<InputStream> httpResponse =
        openStream(sessionId, ref, request, cancellationToken, startedAtNanos);
    StreamReadState state = new StreamReadState();
    consumeStream(
        sessionId, ref, httpResponse, deltaConsumer, cancellationToken, startedAtNanos, state);
    List<ToolCallRequest> calls = toToolCalls(state.toolCalls);
    FinishReason finishReason =
        FinishReasonNormalizer.normalize(state.rawFinishReason, !calls.isEmpty());
    ProviderResponse response =
        new ProviderResponse(state.text.toString(), calls, state.usage, finishReason);
    return finalizeResponse(
        sessionId, ref, response, state.observedToolCallDelta, elapsedMs(startedAtNanos));
  }

  private HttpResponse<InputStream> openStream(
      String sessionId,
      Profile.ProviderRef ref,
      ProviderRequest request,
      CancellationToken cancellationToken,
      long startedAtNanos) {
    HttpRequest httpRequest = streamHttpRequest(ref, request);
    HttpClient client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    HttpResponse<InputStream> httpResponse;
    try {
      httpResponse = client.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw cancelledOrTimedOut(cancellationToken);
    } catch (java.io.IOException ioError) {
      ClassifiedProviderFailure classified = classifyFailure(ref, ioError);
      audit(
          sessionId,
          ref,
          null,
          false,
          classified.safeMessage(),
          startedAtNanos,
          classified.category());
      throw new ProviderFailureException(
          "模型提供方调用失败: " + classified.safeMessage(), ioError, classified);
    }
    if (httpResponse.statusCode() >= HTTP_ERROR_STATUS) {
      throw streamHttpFailure(sessionId, ref, httpResponse, startedAtNanos);
    }
    return httpResponse;
  }

  private ProviderFailureException streamHttpFailure(
      String sessionId,
      Profile.ProviderRef ref,
      HttpResponse<InputStream> httpResponse,
      long startedAtNanos) {
    String body = readErrorBody(httpResponse);
    ClassifiedProviderFailure classified =
        errorClassifier.classifyHttp(
            ref.name(),
            providerType(ref.name()),
            httpResponse.statusCode(),
            httpResponse.headers().map(),
            body);
    audit(
        sessionId,
        ref,
        null,
        false,
        classified.safeMessage(),
        startedAtNanos,
        classified.category());
    return new ProviderFailureException("模型提供方调用失败: " + classified.safeMessage(), null, classified);
  }

  private void consumeStream(
      String sessionId,
      Profile.ProviderRef ref,
      HttpResponse<InputStream> httpResponse,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken,
      long startedAtNanos,
      StreamReadState state) {
    AutoCloseable cancelHook = installCancelHook(httpResponse, cancellationToken);
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(httpResponse.body(), StandardCharsets.UTF_8))) {
      readSse(reader, deltaConsumer, cancellationToken, state);
    } catch (RunCancelledException | RunTimedOutException stopped) {
      audit(sessionId, ref, null, false, stopped.getMessage(), startedAtNanos, null);
      throw stopped;
    } catch (java.io.IOException ioError) {
      if (cancellationToken != null && cancellationToken.isCancelled()) {
        RuntimeException stopped = cancelledOrTimedOut(cancellationToken);
        audit(sessionId, ref, null, false, stopped.getMessage(), startedAtNanos, null);
        throw stopped;
      }
      ClassifiedProviderFailure classified = classifyFailure(ref, ioError);
      audit(
          sessionId,
          ref,
          null,
          false,
          classified.safeMessage(),
          startedAtNanos,
          classified.category());
      throw new ProviderFailureException(
          "模型提供方调用失败: " + classified.safeMessage(), ioError, classified);
    } finally {
      closeCancelHook(cancelHook);
    }
  }

  private static AutoCloseable installCancelHook(
      HttpResponse<InputStream> httpResponse, CancellationToken cancellationToken) {
    if (cancellationToken == null) {
      return null;
    }
    return cancellationToken.onCancel(
        () -> {
          try {
            httpResponse.body().close();
          } catch (java.io.IOException ignored) {
            // 关闭上游流即可让读取端退出
          }
        });
  }

  private static void closeCancelHook(AutoCloseable cancelHook) {
    if (cancelHook == null) {
      return;
    }
    try {
      cancelHook.close();
    } catch (Exception closeError) {
      LOG.debug("取消钩子关闭失败");
    }
  }

  private static String readErrorBody(HttpResponse<InputStream> response) {
    try (InputStream body = response.body()) {
      byte[] bytes = body.readNBytes(HTTP_ERROR_BODY_LIMIT);
      return new String(bytes, StandardCharsets.UTF_8);
    } catch (java.io.IOException ignored) {
      return "";
    }
  }

  /** 构造流式请求（端点、鉴权头与请求体在独立方法里组装，保持主流程可读）。 */
  private HttpRequest streamHttpRequest(Profile.ProviderRef ref, ProviderRequest request) {
    ProvidersProperties.Provider config = providerConfig(ref.name());
    String baseUrl = ProviderChatModelFactory.normalizeBaseUrl(config.baseUrl());
    List<ToolCallback> tools = toolSchemaAdapter.toSpringAiTools(request.availableTools());
    return HttpRequest.newBuilder(URI.create(baseUrl + "/v1/chat/completions"))
        .version(HttpClient.Version.HTTP_1_1)
        .timeout(Duration.ofSeconds(120))
        .header("Authorization", "Bearer " + config.apiKey())
        .header("Content-Type", "application/json")
        .header("Accept", "text/event-stream")
        .POST(HttpRequest.BodyPublishers.ofString(streamBody(ref, request, tools)))
        .build();
  }

  private static void readSse(
      BufferedReader reader,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken,
      StreamReadState state)
      throws java.io.IOException {
    String line;
    while ((line = reader.readLine()) != null) {
      if (cancellationToken != null) {
        cancellationToken.throwIfCancelled();
      }
      if (!line.startsWith("data:")) {
        continue;
      }
      String data = line.substring("data:".length()).trim();
      if ("[DONE]".equals(data)) {
        return;
      }
      JsonNode chunk = JSON.readTree(data);
      JsonNode choice =
          chunk.path("choices").isArray() && !chunk.path("choices").isEmpty()
              ? chunk.path("choices").get(0)
              : null;
      if (choice != null) {
        JsonNode delta = choice.path("delta");
        String piece = delta.path("content").asText("");
        if (!piece.isEmpty()) {
          state.text.append(piece);
          if (deltaConsumer != null) {
            deltaConsumer.onTextDelta(piece, true);
          }
        }
        mergeToolCallNodes(state.toolCalls, delta.path("tool_calls"));
        if (delta.path("tool_calls").isArray() && !delta.path("tool_calls").isEmpty()) {
          state.observedToolCallDelta = true;
        }
        JsonNode reason = choice.path("finish_reason");
        if (!reason.isMissingNode() && !reason.isNull() && !reason.asText().isBlank()) {
          state.rawFinishReason = reason.asText();
        }
      }
      state.usage = usageFrom(chunk, state.usage);
    }
  }

  /** 流式读取过程中的可变累加器，避免在同一方法中传递多组单元素数组。 */
  private static final class StreamReadState {
    private final StringBuilder text = new StringBuilder();
    private final Map<Integer, AssistantMessage.ToolCall> toolCalls = new LinkedHashMap<>();
    private Usage usage;
    private String rawFinishReason;
    private boolean observedToolCallDelta;
  }

  private String streamBody(
      Profile.ProviderRef ref, ProviderRequest request, List<ToolCallback> tools) {
    ObjectNode root = JSON.createObjectNode();
    root.put("model", ref.model());
    root.put("stream", true);
    root.putObject("stream_options").put("include_usage", true);
    if (ref.temperature() != null) {
      root.put("temperature", ref.temperature());
    }
    ArrayNode messages = root.putArray("messages");
    appendWireMessages(messages, request);
    // 068：流式路径绕过了 OpenAiChatOptions，必须在 wire JSON 里自行带 response_format。
    if (nativeStructuredOutput(ref, request.outputSchema())) {
      ObjectNode format = root.putObject("response_format");
      format.put("type", "json_schema");
      ObjectNode jsonSchema = format.putObject("json_schema");
      jsonSchema.put("name", structuredOutputName(request.outputSchema()));
      // OutputSchemaSpec.strict 只控制是否拒绝 Markdown 围栏，不是上游 strict JSON Schema 模式；
      // 后者要求所有对象 additionalProperties:false 且字段全部必填，内置 Schema 并不满足，透传 true 会被上游 400。
      jsonSchema.put("strict", false);
      try {
        jsonSchema.set("schema", JSON.readTree(request.outputSchema().jsonSchema()));
      } catch (java.io.IOException ignored) {
        // 构造期已校验过 Schema 可解析；这里兜底为「不带 response_format」，让 PromptBuilder + 本地校验接手。
        root.remove("response_format");
      }
    }
    if (!tools.isEmpty()) {
      ArrayNode toolNodes = root.putArray("tools");
      for (ToolCallback tool : tools) {
        ObjectNode function = toolNodes.addObject().put("type", "function").putObject("function");
        function.put("name", tool.getToolDefinition().name());
        function.put("description", tool.getToolDefinition().description());
        try {
          function.set("parameters", JSON.readTree(tool.getToolDefinition().inputSchema()));
        } catch (java.io.IOException ignored) {
          function.putObject("parameters").put("type", "object");
        }
      }
    }
    return root.toString();
  }

  private ProvidersProperties.Provider providerConfig(String name) {
    for (ProvidersProperties.Provider provider : properties.providers()) {
      if (provider.name().equals(name)) {
        return provider;
      }
    }
    throw new ProviderNotFoundException(name);
  }

  private static void mergeToolCallNodes(
      Map<Integer, AssistantMessage.ToolCall> merged, JsonNode calls) {
    if (calls == null || !calls.isArray()) {
      return;
    }
    for (JsonNode call : calls) {
      int index = call.path("index").asInt(merged.size());
      AssistantMessage.ToolCall existing = merged.get(index);
      JsonNode function = call.path("function");
      String id = textOrEmpty(call, "id");
      String name = textOrEmpty(function, "name");
      String arguments = textOrEmpty(function, "arguments");
      if (existing == null) {
        merged.put(index, new AssistantMessage.ToolCall(id, "function", name, arguments));
        continue;
      }
      merged.put(
          index,
          new AssistantMessage.ToolCall(
              firstText(id, existing.id()),
              firstText("function", existing.type()),
              firstText(name, existing.name()),
              mergeArguments(existing.arguments(), arguments)));
    }
  }

  private static String textOrEmpty(JsonNode node, String field) {
    if (node == null || node.isMissingNode() || !node.hasNonNull(field)) {
      return "";
    }
    return node.path(field).asText("");
  }

  private static Usage usageFrom(JsonNode chunk, Usage current) {
    JsonNode usage = chunk.path("usage");
    if (usage.isMissingNode() || usage.isNull()) {
      return current;
    }
    return new Usage(
        intOrNull(usage, JSON_PROMPT_TOKENS),
        intOrNull(usage, JSON_COMPLETION_TOKENS),
        intOrNull(usage, JSON_TOTAL_TOKENS),
        cachedReadTokens(usage),
        intOrNull(usage, JSON_CACHE_CREATION_INPUT_TOKENS));
  }

  private static Integer intOrNull(JsonNode node, String field) {
    return node.path(field).isNumber() ? node.path(field).asInt() : null;
  }

  private static Integer cachedReadTokens(JsonNode usage) {
    JsonNode details = usage.path(JSON_PROMPT_TOKENS_DETAILS);
    if (details.isMissingNode() || details.isNull()) {
      return null;
    }
    return intOrNull(details, JSON_CACHED_TOKENS);
  }

  /**
   * 把结构化消息追加为上游 wire JSON；无结构化消息时保持单条 user 文本。
   *
   * <p>PRD-Q04：流式路径绕过了 {@code SpringAiMessageMapper}，含图用户消息必须在 wire JSON 里自行序列化为 OpenAI 多模态 content
   * 数组（{@code [{"type":"text"},{ "type":"image_url",
   * "image_url":{"url":"data:<mime>;base64,..."}}]}）， 否则流式请求会静默丢图。
   */
  private void appendWireMessages(ArrayNode messages, ProviderRequest request) {
    if (!request.hasStructuredMessages()) {
      messages.addObject().put("role", "user").put("content", request.content());
      return;
    }
    for (ChatMessage message : request.messages()) {
      appendWireMessage(messages, message);
    }
  }

  private void appendWireMessage(ArrayNode messages, ChatMessage message) {
    if (message.role() == ChatMessage.Role.ASSISTANT) {
      appendWireAssistant(messages, message);
      return;
    }
    ObjectNode node = messages.addObject();
    if (message.role() == ChatMessage.Role.TOOL_RESULT) {
      node.put("role", "tool")
          .put("tool_call_id", message.toolCallId())
          .put("name", message.toolName())
          .put("content", nullSafe(message.content()));
      return;
    }
    boolean isUser = message.role() == ChatMessage.Role.USER;
    node.put("role", isUser ? "user" : "system");
    if (isUser && !message.parts().isEmpty()) {
      appendWireUserContent(node, message);
      return;
    }
    node.put("content", nullSafe(message.content()));
  }

  /**
   * PRD-Q04：把用户消息写成多模态 content 数组。
   *
   * <p>图片以 {@code data:<mime>;base64,<...>} 内联——这是上游协议要求的形态，<b>仅存在于本次 wire 请求体</b>，绝不落库；
   * 数据库与会话历史里只有 {@code mediaId}。读图失败时改为文本占位说明（不静默丢图）。
   */
  private void appendWireUserContent(ObjectNode node, ChatMessage message) {
    ArrayNode content = node.putArray("content");
    List<String> texts = new ArrayList<>();
    if (message.content() != null && !message.content().isEmpty()) {
      texts.add(message.content());
    }
    List<com.qualityos.core.media.ImagePart> images = new ArrayList<>();
    for (com.qualityos.core.media.ContentPart part : message.parts()) {
      if (part instanceof com.qualityos.core.media.ImagePart image) {
        images.add(image);
      } else if (part.text() != null && !part.text().isEmpty()) {
        texts.add(part.text());
      }
    }
    if (!texts.isEmpty()) {
      content.addObject().put("type", "text").put("text", String.join("\n", texts));
    }
    for (com.qualityos.core.media.ImagePart image : images) {
      String dataUri = wireDataUri(image);
      if (dataUri == null) {
        content
            .addObject()
            .put("type", "text")
            .put("text", "[image unavailable: mediaId=" + nullSafe(image.mediaId()) + "]");
        continue;
      }
      ObjectNode imageUrl = content.addObject().put("type", "image_url").putObject("image_url");
      imageUrl.put("url", dataUri);
      imageUrl.put("detail", image.detailLevel());
    }
  }

  /** 读取受管图片并编码为 data URI；失败（含未装配存储）返回 null，由调用方降级为文本占位。 */
  private String wireDataUri(com.qualityos.core.media.ImagePart image) {
    if (mediaStore == null) {
      return null;
    }
    try {
      com.qualityos.core.media.MediaAttachment attachment =
          mediaStore
              .find(image.mediaId())
              .orElseThrow(
                  () ->
                      com.qualityos.core.media.MediaValidationException.notFound(image.mediaId()));
      byte[] bytes = mediaStore.readBytes(attachment);
      String base64 = java.util.Base64.getEncoder().encodeToString(bytes);
      return "data:" + attachment.mimeType() + ";base64," + base64;
    } catch (RuntimeException failure) {
      LOG.warn(
          "流式请求读取图片失败，已降级为占位文本：mediaId={} reason={}",
          safe(image.mediaId()),
          safe(failure.getMessage()));
      return null;
    }
  }

  private static void appendWireAssistant(ArrayNode messages, ChatMessage message) {
    ObjectNode node = messages.addObject().put("role", "assistant");
    node.put(
        "content", message.toolCalls().isEmpty() ? nullSafe(message.content()) : message.content());
    if (!message.toolCalls().isEmpty()) {
      ArrayNode calls = node.putArray("tool_calls");
      for (ToolCallRequest call : message.toolCalls()) {
        ObjectNode entry = calls.addObject().put("id", call.id()).put("type", "function");
        ObjectNode function = entry.putObject("function");
        function.put("name", call.name());
        function.put("arguments", nullSafe(call.argumentsJson()));
      }
    }
  }

  private static String nullSafe(String value) {
    return value == null ? "" : value;
  }

  private void audit(
      String sessionId,
      Profile.ProviderRef ref,
      Usage usage,
      boolean success,
      String errorMessage,
      long startedAtNanos,
      FailureCategory failureCategory) {
    // 该重载只用于未拿到响应的失败路径：终止原因必须是 ERROR，不能留 null。
    recordAudit(
        sessionId,
        ref,
        usage,
        success ? null : FinishReason.ERROR,
        failureCategory,
        success,
        errorMessage,
        elapsedMs(startedAtNanos));
  }

  private void recordAudit(
      String sessionId,
      Profile.ProviderRef ref,
      Usage usage,
      FinishReason finishReason,
      FailureCategory failureCategory,
      boolean success,
      String errorMessage,
      long durationMs) {
    String runId = RunContext.currentRunId();
    ProviderAttemptContext.AttemptMeta attempt = ProviderAttemptContext.currentOrDefault();
    try {
      auditor.record(
          new LlmCallAuditEntry(
              sessionId,
              runId,
              attempt.attemptIndex(),
              ref.name(),
              ref.model(),
              usage,
              finishReason,
              failureCategory,
              attempt.recoveryAction(),
              success,
              errorMessage,
              durationMs));
    } catch (RuntimeException auditError) {
      if (!success) {
        LOG.error(
            "失败路径审计写入失败：sessionId={} error={}", safe(sessionId), safe(auditError.getMessage()));
      } else {
        LOG.error(
            "成功路径审计写入失败（fail-open，不影响业务结果）：sessionId={} error={}",
            safe(sessionId),
            safe(auditError.getMessage()));
      }
    }
  }

  private static String mergeArguments(String current, String incoming) {
    if (incoming == null || incoming.isEmpty()) {
      return current == null ? "" : current;
    }
    if (current == null || current.isEmpty() || incoming.startsWith(current)) {
      return incoming;
    }
    if (current.startsWith(incoming)) {
      return current;
    }
    return current + incoming;
  }

  private static String firstText(String preferred, String fallback) {
    if (preferred != null && !preferred.isBlank()) {
      return preferred;
    }
    return fallback == null ? "" : fallback;
  }

  private static List<ToolCallRequest> toToolCalls(Map<Integer, AssistantMessage.ToolCall> calls) {
    List<ToolCallRequest> requests = new ArrayList<>();
    int index = 0;
    String runId = RunContext.currentRunId();
    int turn = 1;
    RunContext context = RunContext.current();
    if (context != null) {
      turn = context.turn();
    }
    for (AssistantMessage.ToolCall call : calls.values()) {
      String id = call.id();
      if (id.isBlank()) {
        String prefix = runId == null ? "local" : runId;
        id = "call-" + prefix + "-" + turn + "-" + index;
      }
      requests.add(new ToolCallRequest(id, call.name(), call.arguments()));
      index++;
    }
    return requests;
  }

  private static RuntimeException cancelledOrTimedOut(CancellationToken token) {
    if (token != null && token.cause() == CancellationToken.Cause.TIMED_OUT) {
      return new RunTimedOutException("运行超过受理时限");
    }
    return new RunCancelledException("运行已取消");
  }

  /**
   * 组装 Spring AI 选项；068 起在模型原生支持时附带 {@code response_format: json_schema}。
   *
   * <p><b>为什么只有原生支持才发</b>：不支持 {@code json_schema} 的上游会直接 400；此时由 {@code PromptBuilder} 追加确定性指令、由
   * {@code ReActLoop} 本地校验兜底，请求体里一个字段都不改。
   *
   * @param outputSchema 本次运行期望的结构化输出规格；{@code null} 表示自由文本
   */
  private ChatOptions buildOptions(
      Profile.ProviderRef ref,
      List<ToolCallback> tools,
      boolean stream,
      com.qualityos.core.schema.OutputSchemaSpec outputSchema) {
    if (ProvidersProperties.TYPE_DASHSCOPE.equals(providerType(ref.name()))) {
      DashScopeChatOptions.DashScopeChatOptionsBuilder builder =
          DashScopeChatOptions.builder()
              .withModel(ref.model())
              .withInternalToolExecutionEnabled(false);
      if (ref.temperature() != null) {
        builder.withTemperature(ref.temperature());
      }
      if (!tools.isEmpty()) {
        builder.withToolCallbacks(tools);
      }
      if (nativeStructuredOutput(ref, outputSchema)) {
        builder.withResponseFormat(
            com.alibaba.cloud.ai.dashscope.api.DashScopeResponseFormat.builder()
                .type(com.alibaba.cloud.ai.dashscope.api.DashScopeResponseFormat.Type.JSON_SCHEMA)
                .jsonScheme(
                    com.alibaba.cloud.ai.dashscope.api.DashScopeResponseFormat.JsonSchemaConfig
                        .builder()
                        .name(structuredOutputName(outputSchema))
                        .schema(outputSchema.jsonSchema())
                        .strict(false)
                        .build())
                .build());
      }
      return builder.build();
    }
    OpenAiChatOptions.Builder builder =
        OpenAiChatOptions.builder().model(ref.model()).internalToolExecutionEnabled(false);
    if (stream) {
      builder.streamUsage(true);
    }
    if (ref.temperature() != null) {
      builder.temperature(ref.temperature());
    }
    if (!tools.isEmpty()) {
      builder.toolCallbacks(tools);
    }
    if (nativeStructuredOutput(ref, outputSchema)) {
      builder.responseFormat(openAiResponseFormat(outputSchema));
    }
    return builder.build();
  }

  /** 068：只有「本次确实要求结构化输出」且「该模型声明支持原生 json_schema」时才透传。 */
  private boolean nativeStructuredOutput(
      Profile.ProviderRef ref, com.qualityos.core.schema.OutputSchemaSpec outputSchema) {
    if (outputSchema == null) {
      return false;
    }
    ModelCapability capability = capabilityRegistry.resolve(ref.name(), ref.model());
    return capability != null && capability.supportsStructuredOutput();
  }

  /** OpenAI 方言的 {@code response_format}（同步与流式共用同一份组装）。 */
  private static org.springframework.ai.openai.api.ResponseFormat openAiResponseFormat(
      com.qualityos.core.schema.OutputSchemaSpec outputSchema) {
    return org.springframework.ai.openai.api.ResponseFormat.builder()
        .type(org.springframework.ai.openai.api.ResponseFormat.Type.JSON_SCHEMA)
        .jsonSchema(
            org.springframework.ai.openai.api.ResponseFormat.JsonSchema.builder()
                .name(structuredOutputName(outputSchema))
                .schema(outputSchema.jsonSchema())
                .strict(false)
                .build())
        .build();
  }

  /**
   * {@code response_format.name}：上游只接受 {@code [a-zA-Z0-9_-]{1,64}}（内置 Schema 名里的 {@code .}
   * 不属于合法字符集）， 因此把其它字符替换为 {@code _} 后再截断，避免内置 {@code qa.*.v1} 名称被上游直接 400。
   */
  private static String structuredOutputName(
      com.qualityos.core.schema.OutputSchemaSpec outputSchema) {
    String name = outputSchema == null ? null : outputSchema.name();
    if (name == null || name.isBlank()) {
      return STRUCTURED_OUTPUT_FALLBACK_NAME;
    }
    StringBuilder sanitized =
        new StringBuilder(Math.min(name.length(), RESPONSE_FORMAT_NAME_MAX_LENGTH));
    for (int index = 0;
        index < name.length() && sanitized.length() < RESPONSE_FORMAT_NAME_MAX_LENGTH;
        index++) {
      char ch = name.charAt(index);
      boolean allowed =
          (ch >= 'a' && ch <= 'z')
              || (ch >= 'A' && ch <= 'Z')
              || (ch >= '0' && ch <= '9')
              || ch == '_'
              || ch == '-';
      sanitized.append(allowed ? ch : '_');
    }
    return sanitized.length() == 0 ? STRUCTURED_OUTPUT_FALLBACK_NAME : sanitized.toString();
  }

  private String providerType(String providerName) {
    for (ProvidersProperties.Provider provider : properties.providers()) {
      if (provider.name().equals(providerName)) {
        return provider.effectiveType();
      }
    }
    return ProvidersProperties.TYPE_OPENAI;
  }

  private static Usage mapUsage(ChatResponse response) {
    if (response == null) {
      return null;
    }
    return UsageExtractor.extract(response.getMetadata().getUsage());
  }

  private static FinishReason finishReasonOf(ChatResponse response, Boolean hasToolCalls) {
    if (response == null) {
      return FinishReason.UNKNOWN;
    }
    boolean calls =
        hasToolCalls != null
            ? hasToolCalls
            : !response.getResult().getOutput().getToolCalls().isEmpty();
    return FinishReasonNormalizer.normalize(
        response.getResult().getMetadata().getFinishReason(), calls);
  }

  private static ProviderResponse mapResponse(
      ChatResponse response, Usage usage, FinishReason finishReason) {
    AssistantMessage message = response.getResult().getOutput();
    List<ToolCallRequest> toolCalls =
        message.getToolCalls().stream()
            .map(
                toolCall ->
                    new ToolCallRequest(toolCall.id(), toolCall.name(), toolCall.arguments()))
            .toList();
    return new ProviderResponse(message.getText(), toolCalls, usage, finishReason);
  }

  private static long elapsedMs(long startedAtNanos) {
    return (System.nanoTime() - startedAtNanos) / 1_000_000L;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
