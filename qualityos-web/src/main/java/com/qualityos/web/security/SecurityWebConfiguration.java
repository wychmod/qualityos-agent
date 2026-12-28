package com.qualityos.web.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.security.AuthenticationResolver;
import com.qualityos.web.project.ProjectContextFilter;
import com.qualityos.web.project.ProjectScopeProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** 注册认证过滤器与项目作用域过滤器。顺序在 {@code TraceFilter}（HIGHEST_PRECEDENCE + 10）之后依次递进。 */
@Configuration
@EnableConfigurationProperties({SecurityProperties.class, ProjectScopeProperties.class})
public class SecurityWebConfiguration {

  @Bean
  public AuthenticationResolver authenticationResolver(
      SecurityProperties properties, ProjectScopeProperties projectProperties) {
    return new WebAuthenticationResolver(properties, projectProperties.enforceExplicit());
  }

  @Bean
  public FilterRegistrationBean<AuthenticationFilter> authenticationFilterRegistration(
      AuthenticationResolver authenticationResolver, ObjectMapper objectMapper) {
    FilterRegistrationBean<AuthenticationFilter> registration =
        new FilterRegistrationBean<>(
            new AuthenticationFilter(authenticationResolver, objectMapper));
    registration.setName("authenticationFilter");
    registration.addUrlPatterns("/*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 11);
    return registration;
  }

  @Bean
  public FilterRegistrationBean<ProjectContextFilter> projectContextFilterRegistration(
      ProjectScopeProperties projectProperties,
      SecurityProperties securityProperties,
      ObjectMapper objectMapper) {
    FilterRegistrationBean<ProjectContextFilter> registration =
        new FilterRegistrationBean<>(
            new ProjectContextFilter(projectProperties, securityProperties, objectMapper));
    registration.setName("projectContextFilter");
    registration.addUrlPatterns("/*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 12);
    return registration;
  }
}
