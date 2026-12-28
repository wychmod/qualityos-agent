package com.qualityos.boot.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.trace.TraceContext;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import net.logstash.logback.encoder.LogstashEncoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * H1 门禁验证：logback-spring.xml prod 档 JSON 白名单包含 projectId 与 env，且经 LogstashEncoder 实际序列化 JSON
 * 日志包含并准确恢复两个字段。
 */
class ProjectMdcLogbackWhitelistTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @AfterEach
  void clear() {
    ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("H1：logback-spring.xml prod 档白名单含 projectId/env，且 LogstashEncoder 真实 JSON 输出含并恢复两字段")
  void prodWhitelistAndLogstashEncoderEmitAndRestoreProjectAndEnv() throws Exception {
    try (InputStream in =
        ProjectMdcLogbackWhitelistTest.class.getResourceAsStream("/logback-spring.xml")) {
      assertThat(in).isNotNull();
      String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      int prodIdx = xml.indexOf("<springProfile name=\"prod\">");
      assertThat(prodIdx).isGreaterThan(0);
      String prodBlock = xml.substring(prodIdx);
      assertThat(prodBlock)
          .contains("<includeMdcKeyName>projectId</includeMdcKeyName>")
          .contains("<includeMdcKeyName>env</includeMdcKeyName>");
    }

    LoggerContext lc = (LoggerContext) LoggerFactory.getILoggerFactory();
    LogstashEncoder encoder = new LogstashEncoder();
    encoder.setContext(lc);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_TRACE_ID);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_SPAN_ID);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_SESSION_ID);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_PROFILE_NAME);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_CHANNEL);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_PROJECT_ID);
    encoder.addIncludeMdcKeyName(TraceContext.MDC_ENV);
    encoder.start();

    Logger logger = lc.getLogger("com.qualityos.test.MdcProbe");
    assertThat(MDC.get(TraceContext.MDC_PROJECT_ID)).isNull();
    assertThat(MDC.get(TraceContext.MDC_ENV)).isNull();

    try (ProjectContextHolder.Scope outer =
        ProjectContextHolder.open(new ProjectContext("order", "fat"))) {
      LoggingEvent outerEvent =
          new LoggingEvent(Logger.FQCN, logger, Level.INFO, "outer log", null, null);
      JsonNode outerJson =
          MAPPER.readTree(new String(encoder.encode(outerEvent), StandardCharsets.UTF_8));
      assertThat(outerJson.path("projectId").asText()).isEqualTo("order");
      assertThat(outerJson.path("env").asText()).isEqualTo("fat");

      try (ProjectContextHolder.Scope inner =
          ProjectContextHolder.open(new ProjectContext("payment", "uat"))) {
        LoggingEvent innerEvent =
            new LoggingEvent(Logger.FQCN, logger, Level.INFO, "inner log", null, null);
        JsonNode innerJson =
            MAPPER.readTree(new String(encoder.encode(innerEvent), StandardCharsets.UTF_8));
        assertThat(innerJson.path("projectId").asText()).isEqualTo("payment");
        assertThat(innerJson.path("env").asText()).isEqualTo("uat");
      }
      assertThat(MDC.get(TraceContext.MDC_PROJECT_ID)).isEqualTo("order");
      assertThat(MDC.get(TraceContext.MDC_ENV)).isEqualTo("fat");
    }

    LoggingEvent afterEvent =
        new LoggingEvent(Logger.FQCN, logger, Level.INFO, "after log", null, null);
    JsonNode afterJson =
        MAPPER.readTree(new String(encoder.encode(afterEvent), StandardCharsets.UTF_8));
    assertThat(afterJson.has("projectId")).isFalse();
    assertThat(afterJson.has("env")).isFalse();
    encoder.stop();
  }
}
