package q04support;

import com.qualityos.core.context.ContextLoader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Q04 媒体运行时测试引导类：真 SQLite（V1–V26 全量迁移）+ 真 JPA + 真受管媒体存储。
 *
 * <p>刻意放在 {@code com.qualityos} 之外的 {@code q04support} 包：本仓库的整机测试用
 * {@code @SpringBootApplication(scanBasePackages = "com.qualityos")} 启动 {@code QualityOsRuntime}，
 * 若引导类也落在该包下，会被它们当作组件扫进去，造成重复的 JPA 仓库定义。
 *
 * <p>{@code scanBasePackages} 收编 {@code
 * com.qualityos.boot.media.MediaConfiguration}（与生产同一份装配：安全校验器、 本地受管存储、图片 token 预算），不重写任何生产 Bean ——
 * 测试要验证的正是生产方式。
 */
@SpringBootApplication(scanBasePackages = "com.qualityos.boot.media")
@EnableJpaRepositories(basePackages = "com.qualityos.storage")
@EntityScan(basePackages = "com.qualityos.storage")
public class Q04MediaTestApplication {

  private static final Path WORKSPACE = workspace();

  /** 测试用空上下文加载器：没有任何 Agent 目录，system prompt 为空。 */
  public static ContextLoader contextLoader() {
    return new ContextLoader(WORKSPACE.resolve("agents"), WORKSPACE, WORKSPACE.resolve("skills"));
  }

  private static Path workspace() {
    try {
      return Files.createTempDirectory("qualityos-q04-vision-ws-");
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}
