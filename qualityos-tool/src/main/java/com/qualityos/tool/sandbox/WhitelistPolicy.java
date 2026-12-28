package com.qualityos.tool.sandbox;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.sandbox.WhitelistEntry;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 某一时刻生效的白名单策略（不可变快照）。
 *
 * <p>整体替换而非原地修改：{@code enforce} 每次只 {@code AtomicReference#get()} 一次，保证单次校验看到同一版本快照。
 *
 * <p>PRD-Q02 扩展：{@code allowedRoots} / {@code allowedCommands} / {@code allowedDomainPatterns}
 * 表示全局基线（{@code projectId='*', env='*'}）；{@code scopedRules} 按具体 {@code (projectId, env)}
 * 维护项目环境专属规则。
 */
public record WhitelistPolicy(
    List<Path> allowedRoots,
    Set<String> allowedCommands,
    List<String> allowedDomainPatterns,
    Map<ScopeKey, ScopedRules> scopedRules) {

  public WhitelistPolicy {
    allowedRoots = List.copyOf(canonicalRoots(allowedRoots));
    allowedCommands = (allowedCommands == null) ? Set.of() : Set.copyOf(allowedCommands);
    allowedDomainPatterns =
        (allowedDomainPatterns == null) ? List.of() : List.copyOf(allowedDomainPatterns);
    scopedRules = (scopedRules == null) ? Map.of() : Map.copyOf(scopedRules);
  }

  /** 067 前既有 3 参构造：仅包含全局基线规则。 */
  public WhitelistPolicy(
      List<Path> allowedRoots, Set<String> allowedCommands, List<String> allowedDomainPatterns) {
    this(allowedRoots, allowedCommands, allowedDomainPatterns, Map.of());
  }

  /** 空策略 = 三类全部拒绝（deny-all），不是"不校验"。 */
  public static WhitelistPolicy empty() {
    return new WhitelistPolicy(List.of(), Set.of(), List.of(), Map.of());
  }

  /** 从数据库全量条目构造策略快照（供 Bootstrap 与 Admin 共用唯一真相源）。 */
  public static WhitelistPolicy fromEntries(List<WhitelistEntry> entries) {
    if (entries == null || entries.isEmpty()) {
      return empty();
    }
    List<Path> globalRoots = new ArrayList<>();
    Set<String> globalCommands = new LinkedHashSet<>();
    List<String> globalDomains = new ArrayList<>();

    Map<ScopeKey, MutableBucket> scopedBuckets = new HashMap<>(16);
    for (WhitelistEntry entry : entries) {
      boolean global =
          ProjectContext.WILDCARD.equals(entry.projectId())
              && ProjectContext.WILDCARD.equals(entry.env());
      if (global) {
        addEntry(entry, globalRoots, globalCommands, globalDomains);
      } else {
        ScopeKey key = new ScopeKey(entry.projectId(), entry.env());
        MutableBucket bucket = scopedBuckets.computeIfAbsent(key, ignored -> new MutableBucket());
        addEntry(entry, bucket.roots, bucket.commands, bucket.domains);
      }
    }
    Map<ScopeKey, ScopedRules> frozenScoped = new HashMap<>(scopedBuckets.size());
    for (Map.Entry<ScopeKey, MutableBucket> entry : scopedBuckets.entrySet()) {
      MutableBucket bucket = entry.getValue();
      frozenScoped.put(
          entry.getKey(), new ScopedRules(bucket.roots, bucket.commands, bucket.domains));
    }
    return new WhitelistPolicy(globalRoots, globalCommands, globalDomains, frozenScoped);
  }

  /** 查询指定 (projectId, env) 的专属规则；不存在返回空规则。 */
  public ScopedRules scopedRulesFor(String projectId, String env) {
    ScopedRules found = scopedRules.get(new ScopeKey(projectId, env));
    return found == null ? ScopedRules.EMPTY : found;
  }

  /** 项目+环境作用域键。 */
  public record ScopeKey(String projectId, String env) {}

  /** 某一 (projectId, env) 下的不可变专属规则集合。 */
  public record ScopedRules(
      List<Path> allowedRoots, Set<String> allowedCommands, List<String> allowedDomainPatterns) {

    public static final ScopedRules EMPTY = new ScopedRules(List.of(), Set.of(), List.of());

    public ScopedRules {
      allowedRoots = List.copyOf(canonicalRoots(allowedRoots));
      allowedCommands = (allowedCommands == null) ? Set.of() : Set.copyOf(allowedCommands);
      allowedDomainPatterns =
          (allowedDomainPatterns == null) ? List.of() : List.copyOf(allowedDomainPatterns);
    }
  }

  private static void addEntry(
      WhitelistEntry entry, List<Path> roots, Set<String> commands, List<String> domains) {
    switch (entry.type()) {
      case FILE_PATH:
        roots.add(Path.of(entry.value()).toAbsolutePath().normalize());
        break;
      case SHELL_COMMAND:
        commands.add(entry.value());
        break;
      case HTTP_DOMAIN:
        domains.add(entry.value());
        break;
      default:
        throw new IllegalStateException("未知的白名单类型：" + entry.type());
    }
  }

  private static final class MutableBucket {
    private final List<Path> roots = new ArrayList<>();
    private final Set<String> commands = new LinkedHashSet<>();
    private final List<String> domains = new ArrayList<>();
  }

  private static List<Path> canonicalRoots(List<Path> roots) {
    if (roots == null) {
      return List.of();
    }
    return roots.stream().map(WhitelistPolicy::resolveRealPath).toList();
  }

  static Path resolveRealPath(Path target) {
    Path existing = target;
    Deque<Path> missing = new ArrayDeque<>();
    while (existing != null) {
      try {
        Path real = existing.toRealPath();
        Path result = real;
        for (Path segment : missing) {
          result = result.resolve(segment);
        }
        return result;
      } catch (IOException e) {
        Path parent = existing.getParent();
        Path name = existing.getFileName();
        if (parent == null || name == null) {
          break;
        }
        missing.addFirst(name);
        existing = parent;
      }
    }
    return target;
  }
}
