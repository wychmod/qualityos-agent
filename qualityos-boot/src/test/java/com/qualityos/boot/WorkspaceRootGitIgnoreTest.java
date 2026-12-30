package com.qualityos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Q01（TC-Q01-05 的口径延伸）：默认工作区必须被仓库忽略。
 *
 * <p>{@code qos-agent init} / {@code run} / {@code serve} 在没有 {@code -Dqualityos.root} 时把
 * SQLite、agents、记忆、媒体 全部写进仓库根下的 {@code .qualityos/}（{@code application.yaml} 的 {@code
 * workspace.root: ${qualityos.root:.qualityos}}）。 若 {@code .gitignore} 只保留了更名前的 {@code
 * .sableos/}，任何一次本地跑起来的默认工作区都会成为未跟踪文件， 极易被 {@code git add -A} 连同数据库一起提交。
 *
 * <p>本测试直接核对仓库根 {@code .gitignore} 的生效规则，改动忽略清单时立刻变红。
 */
class WorkspaceRootGitIgnoreTest {

  private static final String DEFAULT_WORKSPACE = ".qualityos";
  private static final String LEGACY_WORKSPACE = ".sableos";

  @Test
  @DisplayName("默认工作区 .qualityos/ 与历史 .sableos/ 都被仓库忽略")
  void defaultWorkspaceIsIgnored() throws IOException {
    Path repoRoot = repoRoot();
    Path gitignore = repoRoot.resolve(".gitignore");
    assertThat(gitignore).as("仓库根的 .gitignore 必须存在").isRegularFile();

    List<String> rules =
        Files.readAllLines(gitignore, StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.isEmpty() && !line.startsWith("#"))
            .toList();

    assertThat(rules).as("默认工作区必须入库忽略，否则本地数据库会被误提交").contains(DEFAULT_WORKSPACE + "/");
    assertThat(rules)
        .as("历史工作区 .sableos/ 的忽略规则不应在更名时被顺手删掉（旧工作区仍在开发者本地）")
        .contains(LEGACY_WORKSPACE + "/");
  }

  private static Path repoRoot() {
    Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
    while (current != null) {
      Path pom = current.resolve("pom.xml");
      if (Files.isRegularFile(pom)) {
        try {
          String text = Files.readString(pom, StandardCharsets.UTF_8);
          // 聚合 POM 的自身 artifactId 是 qualityos-agent-parent（子模块只在 <parent> 里引用它）。
          boolean aggregate =
              text.contains("<artifactId>qualityos-agent-parent</artifactId>")
                  && text.contains("<packaging>pom</packaging>");
          if (aggregate) {
            return current;
          }
        } catch (IOException unreadable) {
          // 继续向上找：读不到就跳过这一层。
        }
      }
      current = current.getParent();
    }
    throw new IllegalStateException("未找到 qualityos-agent-parent 所在的仓库根");
  }
}
