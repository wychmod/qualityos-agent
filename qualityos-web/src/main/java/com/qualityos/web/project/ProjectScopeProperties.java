package com.qualityos.web.project;

import com.qualityos.core.project.ProjectContext;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** PRD-Q02：项目与环境多空间隔离配置。 */
@ConfigurationProperties(prefix = "qualityos.project")
public record ProjectScopeProperties(
    @DefaultValue("false") boolean enforceExplicit,
    @DefaultValue(ProjectContext.DEFAULT_PROJECT_ID) String defaultProjectId,
    @DefaultValue(ProjectContext.DEFAULT_ENV) String defaultEnv) {

  public ProjectScopeProperties {
    if (defaultProjectId == null || defaultProjectId.isBlank()) {
      defaultProjectId = ProjectContext.DEFAULT_PROJECT_ID;
    } else {
      defaultProjectId = defaultProjectId.trim();
      ProjectContext.validateIdentifier("defaultProjectId", defaultProjectId);
    }
    if (defaultEnv == null || defaultEnv.isBlank()) {
      defaultEnv = ProjectContext.DEFAULT_ENV;
    } else {
      defaultEnv = defaultEnv.trim();
      ProjectContext.validateIdentifier("defaultEnv", defaultEnv);
    }
  }

  public static ProjectScopeProperties defaults() {
    return new ProjectScopeProperties(
        false, ProjectContext.DEFAULT_PROJECT_ID, ProjectContext.DEFAULT_ENV);
  }
}
