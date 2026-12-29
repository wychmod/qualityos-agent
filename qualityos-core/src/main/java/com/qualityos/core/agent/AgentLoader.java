package com.qualityos.core.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.memory.MemoryExtractionConfig;
import com.qualityos.core.memory.SensitiveExtractionPolicy;
import com.qualityos.core.profile.AgentMode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.InvalidSchemaException;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Agent 加载器（技术方案 §8.2）：扫 {@code <agentsDir>/<name>/AGENT.md}，把 frontmatter 派生成 {@link Profile} 注册进
 * {@link ProfileRegistry}。
 *
 * <p>坏目录（无 AGENT.md / YAML 破损 / name 与目录名不符 / provider 未登记 / model 为空）只记错误日志并跳过， 不阻断其余
 * Agent，也不阻断启动（spec FR-001 / SC-004）。
 */
public class AgentLoader {

  private static final Logger LOG = LoggerFactory.getLogger(AgentLoader.class);

  private static final String FRONTMATTER_FENCE = "---";
  private static final String CRLF = "\r\n";
  private static final String LINE_BREAK = "\n";

  /** 只在「内联 Schema 被 YAML 读成结构」时用一次，不参与业务序列化，故取默认配置。 */
  private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

  private final Path agentsDir;
  private final Set<String> knownProviders;
  private final Set<String> knownTools;

  /**
   * @param agentsDir Agent 目录根（其下每个子目录一个 Agent）
   * @param knownProviders 实例清单中已登记的 provider 名集合（来自 qualityos.providers）
   */
  public AgentLoader(Path agentsDir, Set<String> knownProviders) {
    this(agentsDir, knownProviders, Set.of());
  }

  /**
   * @param agentsDir Agent 目录根（其下每个子目录一个 Agent）
   * @param knownProviders 实例清单中已登记的 provider 名集合（来自 qualityos.providers）
   * @param knownTools 已注册的工具名集合（来自 {@code ToolRegistry}）；仅用于告警，未命中不拒绝该 Agent
   */
  public AgentLoader(Path agentsDir, Set<String> knownProviders, Set<String> knownTools) {
    this.agentsDir = agentsDir;
    this.knownProviders = Set.copyOf(knownProviders);
    this.knownTools = Set.copyOf(knownTools);
  }

  /**
   * 全量扫描并派生出 Profile 注册表。
   *
   * @return 装载完成的注册表；目录不存在或不可扫描时为空注册表（不抛错）
   */
  public ProfileRegistry loadAll() {
    ProfileRegistry registry = new ProfileRegistry();
    if (!Files.isDirectory(agentsDir)) {
      LOG.info("Agent 目录不存在，跳过加载：dir={}", safe(String.valueOf(agentsDir)));
      return registry;
    }
    for (Path agentDir : listAgentDirs()) {
      try {
        Profile profile = loadAgent(agentDir);
        registry.register(profile);
        LOG.info("Agent 加载成功：name={}", safe(profile.name()));
      } catch (IOException e) {
        LOG.error(
            "Agent 目录读取失败，已跳过：dir={} reason={}", safe(dirName(agentDir)), safe(e.getMessage()));
      } catch (RuntimeException e) {
        LOG.error("Agent 定义非法，已跳过：dir={} reason={}", safe(dirName(agentDir)), safe(e.getMessage()));
      }
    }
    return registry;
  }

  private List<Path> listAgentDirs() {
    try (Stream<Path> stream = Files.list(agentsDir)) {
      return stream.filter(Files::isDirectory).sorted().toList();
    } catch (IOException e) {
      LOG.error(
          "Agent 目录扫描失败：dir={} reason={}", safe(String.valueOf(agentsDir)), safe(e.getMessage()));
      return List.of();
    }
  }

  private Profile loadAgent(Path agentDir) throws IOException {
    return deriveProfile(agentDir);
  }

  /**
   * 按目录派生 Profile：读 {@code <agentDir>/AGENT.md}，以目录名参与 name 一致性校验。
   *
   * <p>运行时登记（第 30 节 API / 文件监听）必须走本入口，才能与启动扫描抛出同一异常与同一消息。
   *
   * @param agentDir Agent 目录（其名即 Agent 名）
   * @return 派生出的运行配置
   * @throws IOException 主定义文件缺失或不可读
   * @throws IllegalArgumentException 结构或引用违规（消息点名原因）
   */
  public Profile deriveProfile(Path agentDir) throws IOException {
    Path agentFile =
        AgentDefinitionFile.locate(agentDir)
            .orElseThrow(
                () -> new IllegalArgumentException("目录下缺少 " + AgentDefinitionFile.FILE_NAME));
    String markdown = Files.readString(agentFile, StandardCharsets.UTF_8);
    Profile profile = deriveProfile(dirName(agentDir), markdown);
    warnUnknownTools(profile);
    return profile;
  }

  /** 未注册工具只告警、不拒绝该 Agent：工具可能由 MCP 在 Agent 加载之后才注册， 丢弃整个 Agent 会造成「工具到齐了但 Agent 没了」的误伤（FR-005）。 */
  private void warnUnknownTools(Profile profile) {
    if (knownTools.isEmpty()) {
      return;
    }
    for (String tool : profile.allDeclaredTools()) {
      if (!knownTools.contains(tool)) {
        LOG.warn("Agent 引用了未注册的能力，仍完成登记：name={} tool={}", safe(profile.name()), safe(tool));
      }
    }
    // 023：可委派池同样只告警——运行期仍由 ToolAuthorizationService 按目录可用性实时拦截。
    for (String tool : profile.delegation().delegatableTools()) {
      if (!knownTools.contains(tool)) {
        LOG.warn("Agent 声明了未注册的可委派能力，仍完成登记：name={} tool={}", safe(profile.name()), safe(tool));
      }
    }
  }

  private static String dirName(Path dir) {
    Path fileName = dir.getFileName();
    return (fileName == null) ? String.valueOf(dir) : fileName.toString();
  }

  /**
   * 纯内存校验：一段 {@code AGENT.md} 能否派生成名为 {@code expectedName} 的合法定义。
   *
   * <p>写盘前的预校验（第 30 节「生成草稿」与「保存文件」）必须与落盘后的派生走同一套规则，否则会出现「草稿能过、写盘被拒」。故本方法直接委派 {@link
   * #deriveProfile(String, String)}，不另写一份检查。不读文件、不注册。
   *
   * @param agentMarkdown 整份 AGENT.md 文本
   * @param expectedName 期望的 Agent 名（通常等于目录名）
   * @return 派生出的运行配置
   * @throws IllegalArgumentException 结构或引用违规（消息点名原因）
   */
  public Profile parse(String agentMarkdown, String expectedName) {
    return deriveProfile(expectedName, agentMarkdown);
  }

  /** 把 AGENT.md 的 frontmatter 派生成 Profile；任何结构/引用违规都抛 IllegalArgumentException（点名原因）。 */
  Profile deriveProfile(String directoryName, String agentMarkdown) {
    Map<String, Object> frontmatter = parseFrontmatter(agentMarkdown);

    String name = asText(frontmatter.get("name"));
    if (name == null) {
      throw new IllegalArgumentException("frontmatter 缺少 name");
    }
    if (!directoryName.equals(name)) {
      throw new IllegalArgumentException("name(" + name + ") 与目录名(" + directoryName + ") 不一致");
    }

    Map<String, Object> providerMap = asMap(frontmatter.get("provider"));
    if (providerMap == null) {
      throw new IllegalArgumentException("Agent " + name + " 缺少 provider 段");
    }
    String providerName = asText(providerMap.get("name"));
    if (providerName == null) {
      throw new IllegalArgumentException("Agent " + name + " 的 provider.name 为空");
    }
    if (!knownProviders.contains(providerName)) {
      throw new IllegalArgumentException(
          "Agent " + name + " 引用的 provider 未在 qualityos.providers 清单登记：" + providerName);
    }
    String model = asText(providerMap.get("model"));
    if (model == null) {
      throw new IllegalArgumentException(
          "Agent " + name + " 的 provider.model 为空（provider=" + providerName + "）");
    }

    Map<String, Object> identityMap = asMap(frontmatter.get("identity"));
    Profile.Identity identity =
        (identityMap == null)
            ? null
            : new Profile.Identity(
                asText(identityMap.get("agent_name")), asText(identityMap.get("prompt")));

    Map<String, Object> settingsMap = asMap(frontmatter.get("settings"));
    Profile.Settings settings =
        (settingsMap == null)
            ? new Profile.Settings(null, null)
            : new Profile.Settings(
                intValue(settingsMap.get("max_iterations")),
                intValue(settingsMap.get("max_history_turns")));

    List<String> tools = asTextList(frontmatter.get("tools"));
    Profile.ToolDiscoveryConfig toolDiscovery =
        parseToolDiscovery(frontmatter.get("tool_discovery"), tools);
    Profile.DelegationConfig delegation = parseDelegation(frontmatter.get("delegation"), name);
    MemoryExtractionConfig memoryExtraction =
        parseMemoryExtraction(frontmatter.get("memory_extraction"), name);
    Profile.RepeatedFailureConfig repeatedFailure =
        parseRepeatedFailure(frontmatter.get("repeated_failure"), name);
    AgentMode mode = parseAgentMode(frontmatter.get("mode"), name);
    boolean allowMemoryInQa =
        parseBooleanFlag(frontmatter.get("allow_memory_in_qa"), "allow_memory_in_qa", name);
    OutputSchemaSpec defaultOutputSchema =
        parseOutputSchema(frontmatter.get("output_schema"), name);

    return new Profile(
        name,
        asText(frontmatter.get("description")),
        identity,
        new Profile.ProviderRef(providerName, model, doubleValue(providerMap.get("temperature"))),
        tools,
        asTextList(frontmatter.get("mcp_servers")),
        asTextList(frontmatter.get("channels")),
        parseSchedules(frontmatter.get("schedules")),
        asTextList(frontmatter.get("bootstrap")),
        settings,
        toolDiscovery,
        delegation,
        memoryExtraction,
        repeatedFailure,
        asTextList(frontmatter.get("knowledge_bases")),
        mode,
        allowMemoryInQa,
        defaultOutputSchema);
  }

  /** {@code output_schema} 段键名（PMD 常量规则；全类只此一处拼写）。 */
  private static final String KEY_OUTPUT_SCHEMA_NAME = "name";

  private static final String KEY_OUTPUT_SCHEMA_STRICT = "strict";
  private static final String KEY_OUTPUT_SCHEMA_MAX_REPAIR = "max_repair_attempts";
  private static final String KEY_OUTPUT_SCHEMA_INLINE = "json_schema";

  /**
   * 068：解析可选 {@code output_schema} 段。
   *
   * <p>缺失即 {@code null}（自由文本），对既有 {@code AGENT.md} 100% 向后兼容（FR-007）。结构违规一律抛 {@link
   * IllegalArgumentException}，与解析其它段的口径一致：静默回落会让「声明了 Schema」的 Agent 悄悄退回自由文本，运维看到的
   * 行为与文件内容不符。解析与强校验复用 {@link QaSchemaCatalog}，因此内联 Schema 的体积 / 方言 / 外部 {@code $ref}
   * 检查在加载期就完成（坏定义不会拖到第一次运行）。
   */
  private static OutputSchemaSpec parseOutputSchema(Object value, String agentName) {
    if (value == null) {
      return null;
    }
    Map<String, Object> section = asMap(value);
    if (section == null) {
      throw new IllegalArgumentException("Agent " + agentName + " 的 output_schema 必须是映射");
    }
    String schemaName = asText(section.get(KEY_OUTPUT_SCHEMA_NAME));
    String inline = textBlock(section.get(KEY_OUTPUT_SCHEMA_INLINE));
    boolean strict =
        parseBooleanFlag(
            section.get(KEY_OUTPUT_SCHEMA_STRICT), KEY_OUTPUT_SCHEMA_STRICT, agentName);
    Integer maxRepair = parseRepairAttempts(section.get(KEY_OUTPUT_SCHEMA_MAX_REPAIR), agentName);
    try {
      return QaSchemaCatalog.shared()
          .resolve(
              schemaName,
              inline,
              strict,
              maxRepair == null ? OutputSchemaSpec.DEFAULT_MAX_REPAIR_ATTEMPTS : maxRepair);
    } catch (InvalidSchemaException invalid) {
      throw new IllegalArgumentException(
          "Agent " + agentName + " 的 output_schema 非法：" + invalid.getMessage(), invalid);
    }
  }

  /** 纠偏次数必须是整数且落在 {@code [0, 3]}；字符串/小数/布尔等类型错误显式拒绝而不是静默取默认值。 */
  private static Integer parseRepairAttempts(Object value, String agentName) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof Integer || value instanceof Long)) {
      throw new IllegalArgumentException(
          "Agent " + agentName + " 的 output_schema.max_repair_attempts 必须是整数");
    }
    long attempts = ((Number) value).longValue();
    if (attempts < OutputSchemaSpec.MIN_REPAIR_ATTEMPTS
        || attempts > OutputSchemaSpec.MAX_REPAIR_ATTEMPTS) {
      throw new IllegalArgumentException(
          "Agent "
              + agentName
              + " 的 output_schema.max_repair_attempts 必须在 "
              + OutputSchemaSpec.MIN_REPAIR_ATTEMPTS
              + ".."
              + OutputSchemaSpec.MAX_REPAIR_ATTEMPTS
              + " 之间");
    }
    return (int) attempts;
  }

  /** 多行块标量在 YAML 里可能被读成 Map/List（例如直接写 JSON 对象）；此时按 JSON 原文交给 Schema 校验器判定。 */
  private static String textBlock(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof String text) {
      String trimmed = text.strip();
      return trimmed.isEmpty() ? null : trimmed;
    }
    try {
      return JSON_MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException serialization) {
      throw new IllegalArgumentException(
          "output_schema.json_schema 不是可序列化的 JSON 结构：" + serialization.getOriginalMessage(),
          serialization);
    }
  }

  private static AgentMode parseAgentMode(Object value, String agentName) {
    if (value == null) {
      return AgentMode.GENERAL;
    }
    if (!(value instanceof String text)) {
      throw new IllegalArgumentException("Agent " + agentName + " 的 mode 必须是字符串（qa 或 general）");
    }
    return AgentMode.parse(text);
  }

  private static boolean parseBooleanFlag(Object value, String key, String agentName) {
    if (value == null) {
      return false;
    }
    if (value instanceof Boolean flag) {
      return flag;
    }
    throw new IllegalArgumentException("Agent " + agentName + " 的 " + key + " 必须是布尔值");
  }

  /** {@code repeated_failure} 段键名（PMD 常量规则；全类只此一处拼写）。 */
  private static final String KEY_REPEATED_FAILURE_ENABLED = "enabled";

  private static final String KEY_REPEATED_FAILURE_THRESHOLD = "threshold";

  /**
   * 035 US3：解析可选 {@code repeated_failure} 段。
   *
   * <p>缺失即 {@link Profile.RepeatedFailureConfig#DISABLED}，对既有 {@code AGENT.md} 100% 向后兼容（FR-013
   * 默认关闭）。 阈值越界直接抛 {@link IllegalArgumentException}（与本类既有单目录容错一致）：静默回落会让「配了 1 想收紧」变成 「按默认 3
   * 执行」，运维看到的行为与配置不符。
   */
  private static Profile.RepeatedFailureConfig parseRepeatedFailure(
      Object value, String agentName) {
    Map<String, Object> section = asMap(value);
    if (section == null) {
      return Profile.RepeatedFailureConfig.DISABLED;
    }
    boolean enabled = Boolean.TRUE.equals(section.get(KEY_REPEATED_FAILURE_ENABLED));
    Integer threshold = intValue(section.get(KEY_REPEATED_FAILURE_THRESHOLD));
    if (threshold == null) {
      threshold = Profile.RepeatedFailureConfig.DEFAULT_THRESHOLD;
    }
    if (threshold < Profile.RepeatedFailureConfig.MIN_THRESHOLD) {
      throw new IllegalArgumentException(
          "Agent "
              + agentName
              + " 的 repeated_failure.threshold 必须 ≥ "
              + Profile.RepeatedFailureConfig.MIN_THRESHOLD);
    }
    return new Profile.RepeatedFailureConfig(enabled, threshold);
  }

  /** {@code memory_extraction} 段键名（PMD 常量规则；全类只此一处拼写）。 */
  private static final String KEY_MEMEX_ENABLED = "enabled";

  private static final String KEY_MEMEX_PROVIDER = "provider";
  private static final String KEY_MEMEX_MODEL = "model";
  private static final String KEY_MEMEX_ALLOWED_CHANNELS = "allowed_channels";
  private static final String KEY_MEMEX_ALLOWED_VISIBILITIES = "allowed_visibilities";
  private static final String KEY_MEMEX_DEFAULT_TTL_DAYS = "default_ttl_days";
  private static final String KEY_MEMEX_MAX_CANDIDATES = "max_candidates_per_run";
  private static final String KEY_MEMEX_SENSITIVE_POLICY = "sensitive_policy";

  /**
   * 027：解析可选 {@code memory_extraction} 段。缺失时派生为 {@link MemoryExtractionConfig#disabled()}，对既有
   * {@code AGENT.md} 100% 向后兼容；结构违规抛 {@link IllegalArgumentException}（与本类既有单目录容错一致）。
   */
  private static MemoryExtractionConfig parseMemoryExtraction(Object value, String agentName) {
    Map<String, Object> extractionMap = asMap(value);
    if (extractionMap == null) {
      return MemoryExtractionConfig.disabled();
    }
    boolean enabled = Boolean.TRUE.equals(extractionMap.get(KEY_MEMEX_ENABLED));
    Integer defaultTtlDays = intValue(extractionMap.get(KEY_MEMEX_DEFAULT_TTL_DAYS));
    if (defaultTtlDays != null && defaultTtlDays < 1) {
      throw new IllegalArgumentException(
          "Agent " + agentName + " 的 memory_extraction.default_ttl_days 必须为正整数");
    }
    Integer maxCandidates = intValue(extractionMap.get(KEY_MEMEX_MAX_CANDIDATES));
    boolean maxCandidatesOutOfRange =
        maxCandidates != null
            && (maxCandidates < 1 || maxCandidates > MemoryExtractionConfig.HARD_MAX_CANDIDATES);
    if (maxCandidatesOutOfRange) {
      throw new IllegalArgumentException(
          "Agent "
              + agentName
              + " 的 memory_extraction.max_candidates_per_run 必须在 1.."
              + MemoryExtractionConfig.HARD_MAX_CANDIDATES
              + " 之间");
    }
    SensitiveExtractionPolicy policy =
        parseSensitivePolicy(extractionMap.get(KEY_MEMEX_SENSITIVE_POLICY), agentName);
    return new MemoryExtractionConfig(
        enabled,
        asText(extractionMap.get(KEY_MEMEX_PROVIDER)),
        asText(extractionMap.get(KEY_MEMEX_MODEL)),
        new java.util.LinkedHashSet<>(asTextList(extractionMap.get(KEY_MEMEX_ALLOWED_CHANNELS))),
        new java.util.LinkedHashSet<>(
            asTextList(extractionMap.get(KEY_MEMEX_ALLOWED_VISIBILITIES))),
        defaultTtlDays,
        maxCandidates == null ? MemoryExtractionConfig.DEFAULT_MAX_CANDIDATES : maxCandidates,
        policy);
  }

  private static SensitiveExtractionPolicy parseSensitivePolicy(Object value, String agentName) {
    String text = asText(value);
    if (text == null) {
      return SensitiveExtractionPolicy.FLAG_FOR_REVIEW;
    }
    try {
      return SensitiveExtractionPolicy.valueOf(text.toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Agent "
              + agentName
              + " 的 memory_extraction.sensitive_policy 必须是 SKIP 或 FLAG_FOR_REVIEW，收到: "
              + text,
          e);
    }
  }

  /** {@code delegation} 段键名（PMD 常量规则；全类只此一处拼写）。 */
  private static final String KEY_DELEGATION_ENABLED = "enabled";

  private static final String KEY_DELEGATION_MAX_WORK_ORDERS = "max_work_orders";
  private static final String KEY_DELEGATION_ALLOW_INTERACTION = "allow_interaction";
  private static final String KEY_DELEGATION_DELEGATABLE_TOOLS = "delegatable_tools";
  private static final String KEY_DELEGATION_ALLOWED_TARGETS = "allowed_targets";
  private static final String KEY_DELEGATION_ALLOWED_DELEGATES = "allowed_delegates";
  private static final String KEY_DELEGATION_MAX_DEPTH = "max_depth";
  private static final String KEY_DELEGATION_ALLOW_ASYNC = "allow_async";
  private static final String KEY_DELEGATION_TARGET = "target";
  private static final String KEY_DELEGATION_ALLOWED_TOOLS = "allowed_tools";
  private static final String KEY_DELEGATION_ALLOWED_DATA_FIELDS = "allowed_data_fields";

  /**
   * 023：解析可选 {@code delegation} 段。缺失时派生为 {@link Profile.DelegationConfig#DISABLED}，对既有 {@code
   * AGENT.md} 100% 向后兼容；结构违规抛 {@link IllegalArgumentException}（与本类既有单目录容错一致）。
   */
  private static Profile.DelegationConfig parseDelegation(Object value, String agentName) {
    Map<String, Object> delegationMap = asMap(value);
    if (delegationMap == null) {
      return Profile.DelegationConfig.DISABLED;
    }
    boolean enabled = Boolean.TRUE.equals(delegationMap.get(KEY_DELEGATION_ENABLED));
    Integer maxWorkOrders = intValue(delegationMap.get(KEY_DELEGATION_MAX_WORK_ORDERS));
    if (maxWorkOrders != null && maxWorkOrders < 1) {
      throw new IllegalArgumentException(
          "Agent " + agentName + " 的 delegation.max_work_orders 必须为正整数");
    }
    boolean allowInteraction =
        Boolean.TRUE.equals(delegationMap.get(KEY_DELEGATION_ALLOW_INTERACTION));
    Integer maxDepth = intValue(delegationMap.get(KEY_DELEGATION_MAX_DEPTH));
    if (maxDepth != null && Profile.DelegationConfig.depthOutsideRange(maxDepth)) {
      throw new IllegalArgumentException("Agent " + agentName + " 的 delegation.max_depth 必须在 0..2");
    }
    boolean nested = maxDepth != null && maxDepth > 1;
    boolean allowAsync = Boolean.TRUE.equals(delegationMap.get(KEY_DELEGATION_ALLOW_ASYNC));
    java.util.LinkedHashSet<String> delegatableTools =
        new java.util.LinkedHashSet<>(
            asTextList(delegationMap.get(KEY_DELEGATION_DELEGATABLE_TOOLS)));
    if (!nested && delegatableTools.contains(Profile.TOOL_DELEGATE_TASK)) {
      throw new IllegalArgumentException(
          "Agent " + agentName + " 的 delegation.delegatable_tools 不得包含 delegate_task（首版深度 1）");
    }
    List<Profile.DelegationTargetRule> targets =
        parseDelegationTargets(
            delegationMap.get(KEY_DELEGATION_ALLOWED_TARGETS), agentName, nested);
    List<Profile.DelegationTargetRule> merged =
        mergeDelegates(
            targets,
            asTextList(delegationMap.get(KEY_DELEGATION_ALLOWED_DELEGATES)),
            delegatableTools);
    return new Profile.DelegationConfig(
        enabled, maxWorkOrders, allowInteraction, delegatableTools, merged, maxDepth, allowAsync);
  }

  private static List<Profile.DelegationTargetRule> mergeDelegates(
      List<Profile.DelegationTargetRule> explicit,
      List<String> shorthand,
      java.util.Set<String> delegatableTools) {
    List<Profile.DelegationTargetRule> merged = new ArrayList<>(explicit);
    java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
    for (Profile.DelegationTargetRule rule : explicit) {
      seen.add(rule.targetProfileName());
    }
    for (String name : shorthand) {
      if (name == null || name.isBlank() || !seen.add(name)) {
        continue;
      }
      merged.add(new Profile.DelegationTargetRule(name, delegatableTools, java.util.Set.of()));
    }
    return List.copyOf(merged);
  }

  private static List<Profile.DelegationTargetRule> parseDelegationTargets(
      Object value, String agentName, boolean nested) {
    if (!(value instanceof List<?> list)) {
      return List.of();
    }
    List<Profile.DelegationTargetRule> rules = new ArrayList<>(list.size());
    java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
    for (Object item : list) {
      Map<String, Object> ruleMap = asMap(item);
      if (ruleMap == null) {
        continue;
      }
      String target = asText(ruleMap.get(KEY_DELEGATION_TARGET));
      if (target == null) {
        throw new IllegalArgumentException(
            "Agent " + agentName + " 的 delegation.allowed_targets 每项必须给出非空 target");
      }
      if (!seen.add(target)) {
        throw new IllegalArgumentException(
            "Agent " + agentName + " 的 delegation.allowed_targets 目标重复：" + target);
      }
      java.util.LinkedHashSet<String> allowedTools =
          new java.util.LinkedHashSet<>(asTextList(ruleMap.get(KEY_DELEGATION_ALLOWED_TOOLS)));
      if (!nested && allowedTools.contains(Profile.TOOL_DELEGATE_TASK)) {
        throw new IllegalArgumentException(
            "Agent "
                + agentName
                + " 的 delegation.allowed_targets["
                + target
                + "] 不得包含 delegate_task");
      }
      java.util.LinkedHashSet<String> allowedFields =
          new java.util.LinkedHashSet<>(
              asTextList(ruleMap.get(KEY_DELEGATION_ALLOWED_DATA_FIELDS)));
      rules.add(new Profile.DelegationTargetRule(target, allowedTools, allowedFields));
    }
    return List.copyOf(rules);
  }

  /** {@code tool_discovery} 段键名（PMD 常量规则；全类只此两处拼写）。 */
  private static final String KEY_TOOL_DISCOVERY_ENABLED = "enabled";

  private static final String KEY_TOOL_DISCOVERY_DEFERRED = "deferred_tools";

  /**
   * 021：解析可选 {@code tool_discovery} 段。缺省 / {@code enabled: false} 时忽略延迟目录，保持既有工具顺序与可见性； {@code
   * enabled: true} 时延迟目录去重保序，并与常用工具取差集（常用优先，避免同一 schema 发两次）。
   */
  private static Profile.ToolDiscoveryConfig parseToolDiscovery(Object value, List<String> tools) {
    Map<String, Object> discoveryMap = asMap(value);
    if (discoveryMap == null
        || !Boolean.TRUE.equals(discoveryMap.get(KEY_TOOL_DISCOVERY_ENABLED))) {
      return Profile.ToolDiscoveryConfig.DISABLED;
    }
    List<String> deferred = new ArrayList<>();
    for (String name : asTextList(discoveryMap.get(KEY_TOOL_DISCOVERY_DEFERRED))) {
      if (!deferred.contains(name) && !tools.contains(name)) {
        deferred.add(name);
      }
    }
    return Profile.ToolDiscoveryConfig.enabled(deferred);
  }

  private static Map<String, Object> parseFrontmatter(String markdown) {
    String normalized = markdown.replace(CRLF, LINE_BREAK);
    if (!normalized.startsWith(FRONTMATTER_FENCE + LINE_BREAK)) {
      throw new IllegalArgumentException("缺少 frontmatter（--- 围栏）");
    }
    int closingStart = -1;
    int cursor = FRONTMATTER_FENCE.length() + 1;
    while (cursor < normalized.length()) {
      int lineEnd = normalized.indexOf('\n', cursor);
      int end = (lineEnd < 0) ? normalized.length() : lineEnd;
      if (FRONTMATTER_FENCE.equals(normalized.substring(cursor, end).trim())) {
        closingStart = cursor;
        break;
      }
      cursor = end + 1;
    }
    if (closingStart < 0) {
      throw new IllegalArgumentException("frontmatter 围栏未闭合");
    }
    String yamlText = normalized.substring(FRONTMATTER_FENCE.length() + 1, closingStart);
    try {
      Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yamlText);
      Map<String, Object> map = asMap(loaded);
      if (map == null) {
        throw new IllegalArgumentException("frontmatter 不是 YAML 映射");
      }
      return map;
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("frontmatter YAML 解析失败：" + e.getMessage(), e);
    }
  }

  private static List<Profile.ScheduleConfig> parseSchedules(Object value) {
    if (!(value instanceof List<?> list)) {
      return List.of();
    }
    List<Profile.ScheduleConfig> schedules = new ArrayList<>(list.size());
    for (Object item : list) {
      Map<String, Object> scheduleMap = asMap(item);
      if (scheduleMap == null) {
        continue;
      }
      schedules.add(
          new Profile.ScheduleConfig(
              asText(scheduleMap.get("id")),
              asText(scheduleMap.get("cron")),
              asText(scheduleMap.get("zone")),
              asText(scheduleMap.get("message"))));
    }
    return List.copyOf(schedules);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    return (value instanceof Map) ? (Map<String, Object>) value : null;
  }

  private static String asText(Object value) {
    if (value == null) {
      return null;
    }
    String text = String.valueOf(value).trim();
    return text.isEmpty() ? null : text;
  }

  private static List<String> asTextList(Object value) {
    if (!(value instanceof List<?> list)) {
      return List.of();
    }
    List<String> result = new ArrayList<>(list.size());
    for (Object item : list) {
      String text = asText(item);
      if (text != null) {
        result.add(text);
      }
    }
    return List.copyOf(result);
  }

  private static Integer intValue(Object value) {
    return (value instanceof Number number) ? number.intValue() : null;
  }

  private static Double doubleValue(Object value) {
    return (value instanceof Number number) ? number.doubleValue() : null;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
