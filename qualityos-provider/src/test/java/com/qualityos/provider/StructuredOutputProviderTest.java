package com.qualityos.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.provider.LlmCallAuditor;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;

/** 068：Provider 原生 response_format 透传契约（名称合法化、strict 语义与流式请求体）。 */
class StructuredOutputProviderTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("同步调用：response_format.name 合法化（内置名含点），strict 不映射围栏语义")
  void syncRequestSanitizesResponseFormatNameAndKeepsUpstreamStrictModeOff() {
    ChatModel model = mock(ChatModel.class);
    when(model.call(any(Prompt.class)))
        .thenReturn(
            new ChatResponse(
                List.of(new Generation(new AssistantMessage("{\"verdict\":\"PASS\"}")))));
    SpringAiProviderServiceImpl service =
        new SpringAiProviderServiceImpl(
            Map.of("openai-local", model),
            properties("https://example.com"),
            new ToolSchemaAdapter(),
            auditor());
    OutputSchemaSpec spec = QaSchemaCatalog.shared().resolve("qa.quality_gate.v1", null, true, 2);

    service.chat(
        "s",
        profile("openai-local", "gpt-4o"),
        new ProviderRequest("hi", List.of()).withOutputSchema(spec));

    ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
    verify(model).call(captor.capture());
    ChatOptions options = captor.getValue().getOptions();
    assertThat(options).isInstanceOf(OpenAiChatOptions.class);
    ResponseFormat format = ((OpenAiChatOptions) options).getResponseFormat();
    assertThat(format).isNotNull();
    assertThat(format.getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
    assertThat(format.getJsonSchema()).isNotNull();
    assertThat(format.getJsonSchema().getName())
        .isEqualTo("qa_quality_gate_v1")
        .matches("[a-zA-Z0-9_-]{1,64}");
    assertThat(format.getJsonSchema().getStrict()).isFalse();
    assertThat(format.getJsonSchema().getSchema()).containsKey("properties");
  }

  @Test
  @DisplayName("OpenAI 流式调用：wire JSON 带合法 response_format（name 合法化、strict=false）")
  void streamingRequestIncludesSanitizedResponseFormat() throws Exception {
    AtomicReference<String> requestBody = new AtomicReference<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          requestBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] response =
              ("data: {\"choices\":[{\"delta\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}\n\n"
                      + "data: [DONE]\n\n")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
          exchange.sendResponseHeaders(200, response.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(response);
          }
        });
    server.start();
    try {
      String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
      ProvidersProperties properties = properties(baseUrl);
      SpringAiProviderServiceImpl service =
          new SpringAiProviderServiceImpl(
              new ProviderChatModelFactory().build(properties),
              properties,
              new ToolSchemaAdapter(),
              auditor());
      OutputSchemaSpec spec =
          QaSchemaCatalog.shared().resolve("qa.failure_triage.v1", null, true, 2);

      ProviderResponse response =
          service.chatStream(
              "s",
              profile("openai-local", "gpt-4o"),
              new ProviderRequest("hi", List.of()).withOutputSchema(spec),
              null,
              null);

      assertThat(response.content()).isEqualTo("{}");
      JsonNode sent = MAPPER.readTree(requestBody.get());
      assertThat(sent.path("response_format").path("type").asText()).isEqualTo("json_schema");
      JsonNode jsonSchema = sent.path("response_format").path("json_schema");
      assertThat(jsonSchema.path("name").asText())
          .isEqualTo("qa_failure_triage_v1")
          .matches("[a-zA-Z0-9_-]{1,64}");
      assertThat(jsonSchema.path("strict").asBoolean(true)).isFalse();
      assertThat(jsonSchema.path("schema").isObject()).isTrue();
    } finally {
      server.stop(0);
    }
  }

  private static ProvidersProperties properties(String baseUrl) {
    return new ProvidersProperties(
        List.of(new ProvidersProperties.Provider("openai-local", "openai", "test-key", baseUrl)));
  }

  private static Profile profile(String provider, String model) {
    return new Profile(
        "agent",
        null,
        null,
        new Profile.ProviderRef(provider, model, null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(2, 5));
  }

  private static LlmCallAuditor auditor() {
    return (sessionId, provider, model, usage, success, errorMessage, durationMs) -> {};
  }
}
