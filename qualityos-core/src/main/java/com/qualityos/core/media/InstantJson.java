package com.qualityos.core.media;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * {@link Instant} 的 JSON 编解码器（PRD-Q04 修复）。
 *
 * <p><b>为什么需要它</b>：{@link MediaAttachment} 会随 {@code ToolResult} / {@code SessionMessage} 一起写进
 * {@code sessions.messages_json}、{@code run_checkpoints} 等列，而仓储层的 mapper 都是裸 {@code new
 * ObjectMapper()}（未注册 JavaTime 模块，{@code qualityos-core} 也没有 {@code jackson-datatype-jsr310}
 * 依赖）。Jackson 默认不带 {@code java.time} 处理器，序列化 {@code Instant} 会直接抛 {@code
 * InvalidDefinitionException}，导致「MCP 工具返回截图后整条会话写不进库」。
 *
 * <p><b>为什么不用 {@code @JsonFormat} / 注册模块</b>：{@code @JsonFormat} 只是改写出形态，缺少 {@code Instant}
 * 处理器时仍然失败；逐个给多个 mapper 注册模块则会漏掉新加的 mapper（本问题正是这样漏出来的）。编解码器挂在字段上， 任何 mapper
 * 都生效，且不引入新依赖、不改变其它类型的序列化口径。
 *
 * <p>写出形态为 ISO-8601 UTC 字符串（{@link Instant#toString()}，如 {@code 2026-12-29T10:00:00Z}）， 读取兼容
 * ISO-8601 字符串与 epoch 毫秒数字两种形态。无状态、线程安全。
 */
public final class InstantJson {

  private InstantJson() {}

  /** 字段级序列化器：{@code null} 写空。 */
  public static final class Serializer extends JsonSerializer<Instant> {

    @Override
    public void serialize(Instant value, JsonGenerator generator, SerializerProvider provider)
        throws IOException {
      if (value == null) {
        generator.writeNull();
        return;
      }
      generator.writeString(value.toString());
    }
  }

  /**
   * 字段级反序列化器：接受 ISO-8601 字符串与 epoch 毫秒整数。
   *
   * <p>无法识别的形态按 {@link Instant#EPOCH} 处理而不是抛异常——历史行里出现脏值不应让整段会话读不出来， 与 {@link MediaAttachment} 构造器对
   * {@code null} 的归一化口径一致。
   */
  public static final class Deserializer extends JsonDeserializer<Instant> {

    @Override
    public Instant deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      JsonToken token = parser.currentToken();
      if (token == JsonToken.VALUE_NUMBER_INT) {
        return Instant.ofEpochMilli(parser.getLongValue());
      }
      if (token == JsonToken.VALUE_STRING) {
        String raw = parser.getText();
        if (raw == null || raw.isBlank()) {
          return Instant.EPOCH;
        }
        try {
          return Instant.parse(raw.trim());
        } catch (DateTimeParseException unparseable) {
          return Instant.EPOCH;
        }
      }
      if (token == JsonToken.VALUE_NULL) {
        return Instant.EPOCH;
      }
      parser.skipChildren();
      return Instant.EPOCH;
    }
  }
}
