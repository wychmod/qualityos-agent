package com.qualityos.web.security;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 最小可信身份配置。默认 enforced，测试用系统属性改回 unauthenticated-local。 */
@ConfigurationProperties(prefix = "qualityos.security")
public record SecurityProperties(
    @DefaultValue("enforced") String mode,
    @DefaultValue List<Token> tokens,
    Gateway gateway,
    Mtls mtls) {

  public SecurityProperties {
    if (mode == null || mode.isBlank()) {
      mode = "enforced";
    }
    tokens = tokens == null ? List.of() : List.copyOf(tokens);
    if (gateway == null) {
      gateway = new Gateway("", 300);
    }
    if (mtls == null) {
      mtls = new Mtls(false);
    }
  }

  /** 是否要求旧入口在创建会话时也先认证。 */
  public boolean enforced() {
    return !"unauthenticated-local".equals(mode.trim());
  }

  public record Token(
      String id,
      String token,
      @DefaultValue("USER") String type,
      @DefaultValue List<String> roles,
      @DefaultValue List<String> allowedAgents,
      @DefaultValue List<String> allowedProjects,
      @DefaultValue List<String> allowedEnvs) {

    @ConstructorBinding
    public Token {
      roles = roles == null ? List.of() : List.copyOf(roles);
      allowedAgents = allowedAgents == null ? List.of() : List.copyOf(allowedAgents);
      allowedProjects = allowedProjects == null ? List.of() : List.copyOf(allowedProjects);
      allowedEnvs = allowedEnvs == null ? List.of() : List.copyOf(allowedEnvs);
    }

    /** 067 前既有 5 参构造：未指定项目/环境白名单。 */
    public Token(
        String id, String token, String type, List<String> roles, List<String> allowedAgents) {
      this(id, token, type, roles, allowedAgents, List.of(), List.of());
    }
  }

  public record Gateway(
      @DefaultValue("") String sharedSecret, @DefaultValue("300") long maxSkewSeconds) {}

  public record Mtls(@DefaultValue("false") boolean enabled) {}
}
