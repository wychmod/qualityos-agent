package com.qualityos.boot.persona;

import com.qualityos.core.agent.AgentLifecycleService;
import com.qualityos.core.agent.AgentLoader;
import com.qualityos.core.agent.AgentStore;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.persona.PersonaBoundaryValidator;
import com.qualityos.persona.PersonaInstantiator;
import com.qualityos.persona.PersonaPresetCatalog;
import com.qualityos.persona.PersonaService;
import com.qualityos.persona.PersonaStore;
import com.qualityos.provider.ProvidersProperties;
import com.qualityos.tool.ToolRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 人格库装配：内置预设、文件存储、copy-in 实例化与鉴权门面。 */
@Configuration
@EnableConfigurationProperties(PersonaProperties.class)
public class PersonaConfiguration {

  @Bean
  public PersonaPresetCatalog personaPresetCatalog(PersonaProperties properties) {
    return new PersonaPresetCatalog(properties.maxFileBytes());
  }

  @Bean
  public PersonaBoundaryValidator personaBoundaryValidator(
      PersonaProperties properties, @Value("${workspace.root:.qualityos}") String workspaceRoot) {
    return new PersonaBoundaryValidator(
        properties.resolveDir(workspaceRoot), properties.maxFileBytes());
  }

  @Bean
  public PersonaStore personaStore(PersonaBoundaryValidator validator) {
    return new PersonaStore(validator);
  }

  @Bean
  public PersonaInstantiator personaInstantiator(
      ToolRegistry toolRegistry, ProvidersProperties providersProperties) {
    Set<String> knownTools =
        toolRegistry.all().stream().map(QualityTool::getName).collect(Collectors.toSet());
    Map<String, String> providerDefaults = new LinkedHashMap<>();
    for (ProvidersProperties.Provider provider : providersProperties.providers()) {
      if (provider.name() != null && !provider.name().isBlank()) {
        providerDefaults.put(provider.name().trim(), provider.defaultModel());
      }
    }
    return new PersonaInstantiator(knownTools, providerDefaults);
  }

  @Bean
  public PersonaService personaService(
      PersonaPresetCatalog catalog,
      PersonaStore store,
      PersonaInstantiator instantiator,
      AgentLoader agentLoader,
      AgentStore agentStore,
      AgentLifecycleService lifecycleService,
      AccessAuthorizer accessAuthorizer,
      PersonaProperties properties) {
    return PersonaService.create(
        catalog,
        store,
        instantiator,
        agentLoader,
        agentStore,
        lifecycleService,
        accessAuthorizer,
        properties.writesEnabled());
  }
}
