package com.qualityos.web.api;

import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.tool.ToolRegistry;
import com.qualityos.web.api.dto.ToolView;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 工具清单查询（26 节 / PRD-Q02）：按当前项目/环境作用域过滤可用工具，防止跨项目泄漏 MCP 工具 Schema。 */
@RestController
@RequestMapping("/api/v1/tools")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "SPRING_ENDPOINT：enforced 模式下调用 AccessAuthorizer.requireAuthenticated 强制认证。"
            + "EI_EXPOSE_REP2：ToolRegistry 是注入的共享协作者，本类只读其过滤后的快照、不暴露注册表本身。")
public class ToolApiController {

  private final ToolRegistry toolRegistry;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;

  public ToolApiController(ToolRegistry toolRegistry) {
    this(toolRegistry, new DefaultAccessAuthorizer(true), false);
  }

  @Autowired
  public ToolApiController(
      ToolRegistry toolRegistry,
      AccessAuthorizer authorizer,
      SecurityProperties securityProperties) {
    this(toolRegistry, authorizer, securityProperties != null && securityProperties.enforced());
  }

  ToolApiController(ToolRegistry toolRegistry, AccessAuthorizer authorizer, boolean enforced) {
    this.toolRegistry = toolRegistry;
    this.authorizer = authorizer == null ? new DefaultAccessAuthorizer(true) : authorizer;
    this.enforced = enforced;
  }

  @GetMapping
  public ApiResponse<List<ToolView>> list() {
    if (enforced) {
      authorizer.requireAuthenticated(PrincipalContext.current());
    }
    return ApiResponse.ok(
        toolRegistry.all().stream()
            .filter(tool -> toolRegistry.isAvailable(tool.getName()))
            .map(tool -> new ToolView(tool.getName(), tool.getDescription(), tool.getInputSchema()))
            .toList());
  }
}
