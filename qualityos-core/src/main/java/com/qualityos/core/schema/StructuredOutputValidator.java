package com.qualityos.core.schema;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.AbsoluteIri;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.resource.SchemaLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * JSON Schema 硬校验器：把 {@code com.networknt:json-schema-validator:3.0.0} 收在一处，对外只暴露 Jackson 2 类型。
 *
 * <p><b>为什么必须桥接</b>：该库 3.0.0 内部用的是 Jackson 3（{@code tools.jackson.*}），而 {@code qualityos-core}
 * 的公开契约是 Jackson 2（{@code com.fasterxml.jackson.databind.JsonNode}）。因此本类<b>只用 {@code String} +
 * {@link InputFormat#JSON} 与库交互</b>，校验通过后再用本地 Jackson 2 解析成 {@code JsonNode} ——任何 {@code
 * tools.jackson.*} 类型都不得出现在本类的签名或返回值里。
 *
 * <p><b>fail-closed 的外部引用阻断</b>：三层防线，任一命中即拒绝，绝不联网、绝不读盘。
 *
 * <ol>
 *   <li><b>静态扫描</b>：遍历 Schema 文档，任何 {@code $ref} / {@code $dynamicRef} / {@code $recursiveRef} 都必须以
 *       {@code #} 开头（仅允许文档内 JSON Pointer）。{@code http:} / {@code https:} / {@code file:}
 *       以及相对路径一律拒绝——这是 SSRF 与本地文件读取的唯一入口。
 *   <li><b>加载器黑名单</b>：{@link SchemaLoader} 的 {@code block} 谓词拦住除官方 Draft 2020-12 元 Schema 之外的任何
 *       {@code http:} / {@code https:} / {@code file:} IRI，且显式关闭远程抓取。
 *   <li><b>方言白名单</b>：{@code $schema} 只接受 Draft 2020-12，避免借「换方言」把加载引到别的元 Schema 上。
 * </ol>
 *
 * <p><b>线性时间</b>：围栏剥离与静态扫描都是一次前向扫描，不使用嵌套量词正则（ReDoS 安全，research R-04）。
 *
 * <p><b>线程安全</b>：{@link SchemaRegistry} 自带编译缓存，可跨线程共享；{@link ObjectMapper} 与 {@link Schema}
 * 同样是线程安全的只读使用。容器内共享一个实例即可。
 */
public final class StructuredOutputValidator {

  /** 自定义 Schema 文档的字节上限（FR-001）。 */
  public static final int MAX_SCHEMA_BYTES = 65_536;

  /** 对外返回的校验错误条数上限：够定位问题，又不会把响应体撑爆。 */
  static final int MAX_REPORTED_ERRORS = 20;

  /** 单条校验错误的字符上限（含字段路径）。 */
  static final int MAX_ERROR_CHARS = 300;

  /** 校验失败消息里允许点名的 JSON 片段长度上限（只用于说明「不是合法 JSON」）。 */
  private static final int SNIPPET_LIMIT = 48;

  private static final Logger LOG = LoggerFactory.getLogger(StructuredOutputValidator.class);

  /** 官方 Draft 2020-12 元 Schema 的 IRI 前缀：唯一允许被「加载」的外部地址（库自带的离线副本）。 */
  private static final String META_SCHEMA_PREFIX = "https://json-schema.org/draft/2020-12/";

  private static final String META_SCHEMA_IRI = META_SCHEMA_PREFIX + "schema";

  /** Schema 文档里的引用关键字：值不是 {@code #} 开头即视为外部引用。 */
  private static final List<String> REF_KEYWORDS = List.of("$ref", "$dynamicRef", "$recursiveRef");

  /** 这些关键字的直接子节点是「名称 → 子 Schema」映射，属性名本身不是 Schema 关键字。 */
  private static final Set<String> SCHEMA_MAP_KEYWORDS =
      Set.of("properties", "patternProperties", "$defs", "definitions", "dependentSchemas");

  /** 这些关键字的值是数据而非 Schema，不能把数据里恰好出现的 {@code $ref} 当引用校验。 */
  private static final Set<String> DATA_KEYWORDS = Set.of("const", "enum", "default", "examples");

  /**
   * 「在同一个实例位置继续校验子 Schema」的关键字（环检测的边）。
   *
   * <p>与 {@code properties} / {@code items} / {@code additionalProperties}
   * 这类<b>消耗实例</b>的关键字相对：后者每递归 一层就深入实例一层，必然被实例深度收敛（递归树是合法用法）；前者不推进实例位置，任何环都会无限递归。
   */
  private static final List<String> SAME_INSTANCE_ARRAY_KEYWORDS =
      List.of("allOf", "anyOf", "oneOf");

  /** 单值、且在同一实例位置求值的子 Schema 关键字。{@code if}/{@code then}/{@code else} 恒被求值，故属此类。 */
  private static final List<String> SAME_INSTANCE_VALUE_KEYWORDS =
      List.of("not", "if", "then", "else");

  /** 名称 → 子 Schema 映射、且在同一实例位置求值的关键字（属性存在时才求值，但一旦求值即不推进实例）。 */
  private static final String SAME_INSTANCE_MAP_KEYWORD = "dependentSchemas";

  /** 环检测与锚点解析都可能碰到超长路径：错误消息里只回显这么多字符。 */
  private static final int CYCLE_PATH_LIMIT = 120;

  /** 文档内锚点关键字：本地引用 {@code #name} 的解析目标。 */
  private static final List<String> ANCHOR_KEYWORDS = List.of("$anchor", "$dynamicAnchor");

  /** 显式标识关键字：只用于环路径的可读标签。 */
  private static final String IDENTIFIER_KEYWORD = "$id";

  /** 根文档在本地引用索引里的键（空 JSON Pointer）。 */
  private static final String ROOT_POINTER_KEY = "";

  /** JSON Pointer 的段分隔符：引用片段以它开头表示「片段本身就是 Pointer」。 */
  private static final String POINTER_SEPARATOR = "/";

  private static final ObjectMapper JSON =
      new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /** 元 Schema 校验结果里「文档完全不是 Schema」时的错误关键字。 */
  private static final String KEYWORD_TYPE = "type";

  /** JSON Pointer 段允许的连接符（PMD 不把字面量 {@code '_'} 当自解释值，集中成常量）。 */
  private static final char UNDERSCORE = '_';

  /** 文档内 JSON Pointer 引用的前缀：只允许 {@code #} 开头的引用（外部引用一律拒绝）。 */
  private static final String LOCAL_REF_PREFIX = "#";

  private final SchemaRegistry registry;

  /** 官方元 Schema（构造期编译一次，之后只做 validate）。 */
  private final Schema metaSchema;

  /** 默认实例：内置 Schema 目录与各层校验共用，避免每个调用点各自编译一套元 Schema。 */
  private static final class DefaultHolder {
    private static final StructuredOutputValidator INSTANCE = new StructuredOutputValidator();
  }

  /** 共享的默认实例（线程安全）。 */
  public static StructuredOutputValidator shared() {
    return DefaultHolder.INSTANCE;
  }

  public StructuredOutputValidator() {
    this.registry =
        SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder ->
                builder
                    .schemaCacheEnabled(true)
                    .schemaLoader(
                        SchemaLoader.builder()
                            .block(StructuredOutputValidator::isBlockedExternalIri)
                            .fetchRemoteResources(false)
                            .build()));
    this.metaSchema = registry.getSchema(SchemaLocation.of(META_SCHEMA_IRI));
  }

  /**
   * 校验一份 Schema 定义本身是否可用（语法、方言、体积、外部引用、元 Schema 合规）。
   *
   * @param schemaName Schema 名（只用于错误消息定位，可为空）
   * @param jsonSchema Schema 文档原文
   * @throws InvalidSchemaException 任一检查未通过；异常文本只含固定原因与 Schema 名，不回显文档原文
   */
  public void verifySchema(String schemaName, String jsonSchema) {
    String where = (schemaName == null || schemaName.isBlank()) ? "outputSchema" : schemaName;
    if (jsonSchema == null || jsonSchema.isBlank()) {
      throw new InvalidSchemaException(where + ": JSON Schema 不能为空");
    }
    int bytes = jsonSchema.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    if (bytes > MAX_SCHEMA_BYTES) {
      throw new InvalidSchemaException(
          where + ": JSON Schema 超过 " + MAX_SCHEMA_BYTES + " 字节上限（实际 " + bytes + "）");
    }
    JsonNode document = parseSchemaDocument(where, jsonSchema);
    requireSupportedDialect(where, document);
    requireLocalRefsOnly(where, document);
    requireMetaSchemaConformant(where, document);
    requireNoUnboundedRefCycle(where, document);
    compile(where, jsonSchema);
  }

  /**
   * 按给定 Schema 校验一段模型输出。
   *
   * @param spec 期望的 Schema 规格
   * @param rawText 模型原始输出（可能带一层 {@code ```json} 围栏）
   * @return 通过时带解析结果，未通过时带字段路径清单
   */
  public StructuredOutputValidationResult validate(OutputSchemaSpec spec, String rawText) {
    if (spec == null) {
      throw new IllegalArgumentException("spec 不能为空");
    }
    FenceText fenced = FenceText.of(rawText);
    if (fenced.fenced() && spec.strict()) {
      // strict：模型必须直接给裸 JSON。围栏一律按「不是合法 JSON」处理并触发一次纠偏。
      LOG.debug("结构化输出 strict 模式下收到围栏文本，按非法处理：schema={}", safe(spec.name()));
      return StructuredOutputValidationResult.fail(
          List.of("$: strict 模式只接受裸 JSON，不接受 Markdown 代码围栏"), false);
    }
    String body = fenced.text();
    if (body == null || body.isBlank()) {
      return StructuredOutputValidationResult.fail(List.of("$: 模型输出为空，未给出 JSON"), fenced.fenced());
    }
    JsonNode parsed;
    try {
      parsed = JSON.readTree(body);
    } catch (JsonProcessingException notJson) {
      return StructuredOutputValidationResult.fail(
          List.of("$: 不是合法 JSON（" + jsonFailure(notJson) + "）"), fenced.fenced());
    }
    if (parsed == null || parsed.isMissingNode()) {
      return StructuredOutputValidationResult.fail(List.of("$: 不是合法 JSON"), fenced.fenced());
    }
    Schema schema = compile(spec.name(), spec.jsonSchema());
    List<com.networknt.schema.Error> violations;
    try {
      violations = schema.validate(body, InputFormat.JSON);
    } catch (RuntimeException validationFailure) {
      // 库在「输入无法按 JSON 解析」时也可能抛异常；这里同样是可纠偏的失败，不是运行崩溃。
      LOG.debug(
          "结构化输出校验抛异常，按未通过处理：schema={} reason={}",
          safe(spec.name()),
          safe(validationFailure.getClass().getSimpleName()));
      return StructuredOutputValidationResult.fail(
          List.of("$: 无法按 JSON 校验（" + jsonFailure(validationFailure) + "）"), fenced.fenced());
    } catch (StackOverflowError overflow) {
      // 环状 Schema 已在构造期被拒；这里兜住「将来有人放松了 ingress 检查」的回归。
      // 必须在这里转成失败结果：Error 会穿透 ReActLoop / AgentService（两者只兜 RuntimeException），
      // 让同步入口变 500、流式运行停在 ACCEPTED 等看门狗，而不是 FAILED / STRUCTURED_OUTPUT_INVALID。
      LOG.warn("结构化输出校验触发栈溢出，按未通过处理（Schema 可能含不消耗实例的引用环）：schema={}", safe(spec.name()));
      return StructuredOutputValidationResult.fail(
          List.of("$: JSON Schema 无法完成校验（存在不消耗实例位置的引用环）"), fenced.fenced());
    }
    if (violations.isEmpty()) {
      return StructuredOutputValidationResult.pass(parsed, fenced.fenced());
    }
    return StructuredOutputValidationResult.fail(formatViolations(violations), fenced.fenced());
  }

  /** 编译并缓存一份 Schema；失败一律归为 {@link InvalidSchemaException}（入参问题，零模型调用）。 */
  private Schema compile(String schemaName, String jsonSchema) {
    try {
      return registry.getSchema(jsonSchema, InputFormat.JSON);
    } catch (RuntimeException failure) {
      throw new InvalidSchemaException(
          schemaName + ": JSON Schema 无法编译（" + compact(failure.getMessage()) + "）", failure);
    }
  }

  /** 解析 Schema 文档（Jackson 2），语法错即 {@link InvalidSchemaException}。 */
  private static JsonNode parseSchemaDocument(String where, String jsonSchema) {
    try {
      JsonNode document = JSON.readTree(jsonSchema);
      if (document == null || document.isMissingNode()) {
        throw new InvalidSchemaException(where + ": JSON Schema 不是合法 JSON");
      }
      if (!document.isObject() && !document.isBoolean()) {
        throw new InvalidSchemaException(where + ": JSON Schema 必须是 JSON 对象或布尔值（Draft 2020-12）");
      }
      return document;
    } catch (JsonProcessingException notJson) {
      throw new InvalidSchemaException(
          where + ": JSON Schema 不是合法 JSON（" + jsonFailure(notJson) + "）", notJson);
    }
  }

  /** 方言白名单：只接受 Draft 2020-12，避免借 {@code $schema} 把加载引到别处。 */
  private static void requireSupportedDialect(String where, JsonNode document) {
    if (!document.isObject()) {
      return;
    }
    JsonNode dialect = document.get("$schema");
    if (dialect == null || dialect.isNull()) {
      return;
    }
    String value = dialect.isTextual() ? dialect.asText() : "";
    if (!value.startsWith(META_SCHEMA_PREFIX)) {
      throw new InvalidSchemaException(
          where + ": 只支持 Draft 2020-12 方言（$schema 需为 " + META_SCHEMA_IRI + "）");
    }
  }

  /** 静态扫描：任何引用关键字只允许文档内 {@code #} 指针，其余（含相对路径）一律拒绝。 */
  private static void requireLocalRefsOnly(String where, JsonNode document) {
    List<JsonNode> stack = new ArrayList<>();
    stack.add(document);
    while (!stack.isEmpty()) {
      JsonNode current = stack.remove(stack.size() - 1);
      if (current == null) {
        continue;
      }
      if (current.isObject()) {
        for (String keyword : REF_KEYWORDS) {
          requireLocalRef(where, keyword, current.get(keyword));
        }
        Iterator<Map.Entry<String, JsonNode>> fields = current.fields();
        while (fields.hasNext()) {
          Map.Entry<String, JsonNode> field = fields.next();
          collectSchemaChildren(field.getKey(), field.getValue(), stack);
        }
      } else if (current.isArray()) {
        current.elements().forEachRemaining(stack::add);
      }
    }
  }

  /**
   * 只把真正的子 Schema 压栈：跳过 {@code const}/{@code enum} 等数据节点；对 {@code properties}/{@code $defs}
   * 等映射只遍历其值，避免把「属性名恰好叫 {@code $ref}」误判成外部引用。
   */
  private static void collectSchemaChildren(String key, JsonNode value, List<JsonNode> stack) {
    if (value == null || DATA_KEYWORDS.contains(key)) {
      return;
    }
    if (SCHEMA_MAP_KEYWORDS.contains(key) && value.isObject()) {
      value.elements().forEachRemaining(stack::add);
      return;
    }
    stack.add(value);
  }

  /**
   * 拒绝「不消耗实例位置」的 {@code $ref} 环（fail-closed，受理阶段）。
   *
   * <p><b>为什么必须在受理阶段拦</b>：{@code {"$ref":"#"}}、{@code {"allOf":[{"$ref":"#"}]}} 这类文档在 Draft 2020-12
   * 里 是<b>合法</b> Schema——语法、方言、元 Schema 全过，编译也不报错——但校验任意实例时都会在同一实例位置无限递归。 {@code
   * json-schema-validator} 抛出的是 {@link StackOverflowError}（{@code Error}，不是 {@code Exception}）：
   * {@link #validate} 只兜 {@code RuntimeException}，{@code ReActLoop}/{@code AgentService} 也只兜 {@code
   * RuntimeException}，于是 它会一路穿透——同步入口变成 500 而不是 {@code FAILED /
   * STRUCTURED_OUTPUT_INVALID}，流式入口的运行停在 {@code ACCEPTED} 只能等看门狗收成 {@code TIMED_OUT}，两者都远离 FR-001
   * 的「非法 Schema 在受理阶段 400、零模型调用」。
   *
   * <p><b>为什么不能一刀切禁掉环</b>：递归树（{@code children: {items: {$ref: "#/$defs/node"}}}）是最常见的合法用法，
   * 它每递归一层就深入实例一层，必然被实例深度收敛。因此只沿「不推进实例位置」的边（{@code allOf} / {@code anyOf} / {@code oneOf} / {@code
   * not} / {@code if} / {@code then} / {@code else} / {@code dependentSchemas}）判环， {@code
   * properties} / {@code items} / {@code additionalProperties} 等消耗实例的关键字不产生边。
   *
   * @param where 错误消息里的 Schema 名
   * @param document 已通过元 Schema 校验的文档
   * @throws InvalidSchemaException 存在不消耗实例的引用环
   */
  private static void requireNoUnboundedRefCycle(String where, JsonNode document) {
    if (!document.isObject()) {
      return;
    }
    RefTargets targets = RefTargets.of(document);
    List<String> cycle = new ArrayList<>();
    // 必须从**每个**子 Schema 出发搜，而不只是根：环可能只经 properties / items 等消耗实例的关键字才够得着
    // （例：{"properties":{"p":{"$ref":"#/$defs/b"}},"$defs":{"b":{"allOf":[{"$ref":"#/$defs/b"}]}}}）。
    // 那些关键字本身不是「同位置边」，但它们指向的子 Schema 一旦自环，校验到该实例位置时同样无限递归。
    // 每个起点各用一套 DFS 栈：只共享 finished（完整展开过、其下已证明无环的节点），整体仍是 O(V+E)。
    Set<JsonNode> finished = Collections.newSetFromMap(new IdentityHashMap<>());
    for (JsonNode start : targets.allNodes()) {
      if (hasSameInstanceCycle(
          start, targets, new ArrayList<>(), new ArrayList<>(), finished, cycle)) {
        throw new InvalidSchemaException(
            where
                + ": JSON Schema 存在不消耗实例位置的引用环（"
                + String.join(" → ", cycle)
                + "），校验任意输出都会无限递归；请用 properties / items 等消耗实例的关键字打断环");
      }
    }
  }

  /**
   * 在「同一实例位置」图上做深度优先搜索，命中回边即判环。
   *
   * <p><b>图的边</b>：从一个子 Schema 出发，{@code $ref} / {@code $dynamicRef} / {@code $recursiveRef} 的解析目标，
   * 以及七类同位置组合关键字的子 Schema。这些边全部在<b>同一个</b>实例位置上求值，因此它们构成的任何环都会在没有推进实例的 情况下无限递归；{@code properties} /
   * {@code items} / {@code additionalProperties} 等消耗实例的关键字<b>不出边</b>， 递归树因此在图上是一棵有限树，永不被误判。
   *
   * @param path 当前 DFS 路径的标签（仅用于在命中时切出环，命中前不会被清空）
   * @param pathNodes 与 {@code path} 平行的节点表，用于从命中点回切出真正的环
   * @param finished 已完全展开过的节点，避免同一目标被多个分支重复展开
   * @param cycle 命中时写入闭环路径的标签序列；未命中保持为空
   */
  private static boolean hasSameInstanceCycle(
      JsonNode node,
      RefTargets targets,
      List<String> path,
      List<JsonNode> pathNodes,
      Set<JsonNode> finished,
      List<String> cycle) {
    if (node == null || !node.isObject()) {
      return false;
    }
    int start = indexOfIdentity(pathNodes, node);
    if (start >= 0) {
      cycle.addAll(path.subList(start, path.size()));
      cycle.add(labelOf(node, targets));
      return true;
    }
    if (!finished.add(node)) {
      return false;
    }
    path.add(labelOf(node, targets));
    pathNodes.add(node);
    try {
      for (JsonNode next : sameInstanceNeighbours(node, targets)) {
        if (hasSameInstanceCycle(next, targets, path, pathNodes, finished, cycle)) {
          return true;
        }
      }
      return false;
    } finally {
      path.remove(path.size() - 1);
      pathNodes.remove(pathNodes.size() - 1);
    }
  }

  /** 按<b>对象身份</b>查找节点下标（{@link List#indexOf} 走 {@code equals}，两个结构相同的不同子 Schema 会被误认成同一个）。 */
  private static int indexOfIdentity(List<JsonNode> nodes, JsonNode target) {
    for (int index = 0; index < nodes.size(); index++) {
      if (nodes.get(index) == target) {
        return index;
      }
    }
    return -1;
  }

  /**
   * 同一实例位置上的后继：三种引用关键字的解析目标 + 七类同位置组合关键字的值。
   *
   * <p>{@code $dynamicRef} / {@code $recursiveRef} 与 {@code $ref} 一样在<b>同一个</b>实例位置求值（动态锚点只改变「跳到哪个
   * 锚」），因此同样会产生无界环，必须一起参与判环。
   */
  private static List<JsonNode> sameInstanceNeighbours(JsonNode node, RefTargets targets) {
    List<JsonNode> next = new ArrayList<>();
    for (String keyword : REF_KEYWORDS) {
      JsonNode ref = node.get(keyword);
      if (ref != null && ref.isTextual()) {
        JsonNode target = targets.resolve(ref.asText());
        if (target != null) {
          next.add(target);
        }
      }
    }
    next.addAll(keywordChildren(node));
    return next;
  }

  /** 在同一实例位置求值的组合关键字子 Schema（不含 {@code $ref}，它由调用方单独处理）。 */
  private static List<JsonNode> keywordChildren(JsonNode node) {
    List<JsonNode> children = new ArrayList<>();
    for (String keyword : SAME_INSTANCE_ARRAY_KEYWORDS) {
      JsonNode value = node.get(keyword);
      if (value != null && value.isArray()) {
        value.elements().forEachRemaining(children::add);
      }
    }
    for (String keyword : SAME_INSTANCE_VALUE_KEYWORDS) {
      JsonNode value = node.get(keyword);
      if (value != null) {
        children.add(value);
      }
    }
    JsonNode dependent = node.get(SAME_INSTANCE_MAP_KEYWORD);
    if (dependent != null && dependent.isObject()) {
      dependent.elements().forEachRemaining(children::add);
    }
    return children;
  }

  /**
   * 环路径的可读标签：优先 {@code $anchor} / {@code $dynamicAnchor} / {@code $id}，否则用该节点在文档里的 JSON Pointer。
   */
  private static String labelOf(JsonNode node, RefTargets targets) {
    for (String keyword : ANCHOR_KEYWORDS) {
      JsonNode anchor = node == null ? null : node.get(keyword);
      if (anchor != null && anchor.isTextual()) {
        return "#" + anchor.asText();
      }
    }
    JsonNode id = node == null ? null : node.get(IDENTIFIER_KEYWORD);
    if (id != null && id.isTextual()) {
      return "#" + boundLabel(id.asText());
    }
    String pointer = targets.pointerOf(node);
    return pointer == null || pointer.isEmpty() ? "#" : "#" + pointer;
  }

  /** 标签长度上限 + CRLF 净化（错误消息不能带换行，也不能被超长锚点撑爆）。 */
  private static String boundLabel(String value) {
    String text = value == null ? "" : value.replaceAll("[\r\n]", "_");
    return text.length() > CYCLE_PATH_LIMIT ? text.substring(0, CYCLE_PATH_LIMIT) + "…" : text;
  }

  /** 文档内本地引用目标的索引（JSON Pointer 与 {@code $anchor} / {@code $dynamicAnchor}），用于环检测时解析后继。 */
  private static final class RefTargets {

    private final Map<String, JsonNode> pointers = new LinkedHashMap<>();
    private final Map<String, JsonNode> anchors = new LinkedHashMap<>();

    /** 反向索引：节点对象身份 → 它在文档里的 JSON Pointer（环路径标签与遍历起点都用它）。 */
    private final IdentityHashMap<JsonNode, String> locations = new IdentityHashMap<>();

    /** 前向索引：文档顺序的全部子 Schema 节点（对象 / 数组，环检测的遍历起点）。 */
    private final List<JsonNode> nodes = new ArrayList<>();

    /** 待遍历的节点及其在文档里的 JSON Pointer。 */
    private record Pending(JsonNode node, String pointer) {}

    private static RefTargets of(JsonNode document) {
      RefTargets targets = new RefTargets();
      targets.index(document);
      return targets;
    }

    /** 一次前向遍历同时建两份索引；同一锚点重复声明时以先出现者为准（元 Schema 已禁止重复）。 */
    private void index(JsonNode document) {
      List<Pending> stack = new ArrayList<>();
      stack.add(new Pending(document, ""));
      while (!stack.isEmpty()) {
        Pending entry = stack.remove(stack.size() - 1);
        JsonNode current = entry.node();
        String pointer = entry.pointer();
        pointers.putIfAbsent(pointer, current);
        locations.putIfAbsent(current, pointer);
        if (current.isObject() || current.isArray()) {
          nodes.add(current);
        }
        if (current.isObject()) {
          for (String keyword : ANCHOR_KEYWORDS) {
            JsonNode anchor = current.get(keyword);
            if (anchor != null && anchor.isTextual()) {
              anchors.putIfAbsent(anchor.asText(), current);
            }
          }
          Iterator<Map.Entry<String, JsonNode>> fields = current.fields();
          while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            stack.add(
                new Pending(
                    field.getValue(),
                    pointer + POINTER_SEPARATOR + escapePointerSegment(field.getKey())));
          }
        } else if (current.isArray()) {
          int position = 0;
          for (JsonNode child : current) {
            stack.add(new Pending(child, pointer + POINTER_SEPARATOR + position));
            position++;
          }
        }
      }
    }

    /** 解析 {@code #} / {@code #anchor} / {@code #/pointer}；解不出返回 null（悬空引用由库在编译期报错）。 */
    private JsonNode resolve(String ref) {
      if (ref == null || !ref.startsWith(LOCAL_REF_PREFIX)) {
        return null;
      }
      String fragment = ref.substring(LOCAL_REF_PREFIX.length());
      if (fragment.isEmpty()) {
        return pointers.get(ROOT_POINTER_KEY);
      }
      if (fragment.startsWith(POINTER_SEPARATOR)) {
        return pointers.get(fragment);
      }
      return anchors.get(fragment);
    }

    /** 节点在文档里的 JSON Pointer；根节点为空串，未登记返回 null。 */
    private String pointerOf(JsonNode node) {
      return node == null ? null : locations.get(node);
    }

    /** 文档里的全部子 Schema 节点（对象与数组）；环检测从每一个出发，而不只是根。顺序固定，错误消息可复现。 */
    private List<JsonNode> allNodes() {
      return nodes;
    }

    /** JSON Pointer 的段转义（{@code ~} → {@code ~0}、{@code /} → {@code ~1}）。 */
    private static String escapePointerSegment(String segment) {
      return segment.replace("~", "~0").replace("/", "~1");
    }
  }

  /** 单个引用关键字的值：非文本或不是 {@code #} 开头即视为外部引用。 */
  private static void requireLocalRef(String where, String keyword, JsonNode ref) {
    if (ref == null) {
      return;
    }
    if (ref.isTextual() && ref.asText().startsWith(LOCAL_REF_PREFIX)) {
      return;
    }
    throw new InvalidSchemaException(
        where
            + ": 禁止外部引用 "
            + keyword
            + "（仅允许文档内 # 指针），收到 "
            + compact(ref.isTextual() ? ref.asText() : ref.toString()));
  }

  /** Draft 2020-12 元 Schema 校验：{@code {"type": 12345}} 这类非法关键字必须在此失败。 */
  private void requireMetaSchemaConformant(String where, JsonNode document) {
    String text = document.toString();
    List<com.networknt.schema.Error> violations;
    try {
      violations = metaSchema.validate(text, InputFormat.JSON);
    } catch (RuntimeException failure) {
      throw new InvalidSchemaException(
          where + ": JSON Schema 未通过 Draft 2020-12 元 Schema 校验", failure);
    }
    if (violations.isEmpty()) {
      return;
    }
    List<String> paths = formatViolations(violations);
    String first = paths.get(0);
    // 「文档根本不是 Schema」时路径恒为 $ 且关键字是 type，单独给一句更好懂的话。
    if (violations.stream().anyMatch(error -> KEYWORD_TYPE.equals(error.getKeyword()))) {
      throw new InvalidSchemaException(where + ": JSON Schema 结构非法（" + first + "）");
    }
    throw new InvalidSchemaException(
        where + ": JSON Schema 未通过 Draft 2020-12 元 Schema 校验（" + first + "）");
  }

  /** 把库的错误列表折成 {@code <jsonPath>: <message>}，去重、限条数、限长度、CRLF 净化。 */
  static List<String> formatViolations(List<com.networknt.schema.Error> violations) {
    List<String> formatted = new ArrayList<>();
    for (com.networknt.schema.Error violation : violations) {
      if (violation == null) {
        continue;
      }
      String path = jsonPathOf(violation.getInstanceLocation());
      String message = violation.getMessage();
      String entry = path + ": " + (message == null || message.isBlank() ? "未通过校验" : message);
      String bounded = bound(entry);
      if (!formatted.contains(bounded)) {
        formatted.add(bounded);
      }
      if (formatted.size() >= MAX_REPORTED_ERRORS) {
        break;
      }
    }
    if (formatted.isEmpty()) {
      formatted.add("$: 未通过校验");
    }
    return List.copyOf(formatted);
  }

  /** {@code /a/b/0} → {@code $.a.b[0]}；非标识符字段名用 {@code ['…']}。根路径为 {@code $}。 */
  static String jsonPathOf(com.networknt.schema.path.NodePath location) {
    if (location == null) {
      return "$";
    }
    List<String> segments = new ArrayList<>();
    int count = location.getNameCount();
    for (int index = 0; index < count; index++) {
      Object element = location.getElement(index);
      segments.add(element == null ? "" : element.toString());
    }
    if (segments.isEmpty()) {
      return "$";
    }
    StringBuilder path = new StringBuilder("$");
    for (String segment : segments) {
      if (segment.isEmpty()) {
        continue;
      }
      if (isIndex(segment)) {
        path.append('[').append(segment).append(']');
      } else if (isIdentifier(segment)) {
        path.append('.').append(segment);
      } else {
        path.append("['").append(bound(segment)).append("']");
      }
    }
    return path.toString();
  }

  private static boolean isIndex(String segment) {
    for (int index = 0; index < segment.length(); index++) {
      if (!Character.isDigit(segment.charAt(index))) {
        return false;
      }
    }
    return !segment.isEmpty();
  }

  private static boolean isIdentifier(String segment) {
    if (segment.isEmpty()) {
      return false;
    }
    if (!isIdentifierStart(segment.charAt(0))) {
      return false;
    }
    for (int index = 1; index < segment.length(); index++) {
      if (!isIdentifierPart(segment.charAt(index))) {
        return false;
      }
    }
    return true;
  }

  /** 加载器黑名单：只放行库自带的官方元 Schema，其余 http/https/file 一律拦下。 */
  private static boolean isBlockedExternalIri(AbsoluteIri iri) {
    if (iri == null) {
      return false;
    }
    if (iri.toString().startsWith(META_SCHEMA_PREFIX)) {
      return false;
    }
    String scheme = iri.getScheme();
    // 只做 ASCII 折叠：URI scheme 本就是 ASCII，用 equalsIgnoreCase 反而引入 Unicode 大小写映射（SpotBugs
    // IMPROPER_UNICODE）。
    return asciiEqualsIgnoreCase(scheme, "http")
        || asciiEqualsIgnoreCase(scheme, "https")
        || asciiEqualsIgnoreCase(scheme, "file");
  }

  /** ASCII 大小写无关比较（不用 {@code equalsIgnoreCase} / {@code toLowerCase}，避免 Locale 与 Unicode 映射依赖）。 */
  private static boolean asciiEqualsIgnoreCase(String left, String right) {
    if (left == null || left.length() != right.length()) {
      return false;
    }
    for (int index = 0; index < right.length(); index++) {
      char actual = left.charAt(index);
      if (actual >= 'A' && actual <= 'Z') {
        actual = (char) (actual + ('a' - 'A'));
      }
      if (actual != right.charAt(index)) {
        return false;
      }
    }
    return true;
  }

  /** 失败原因的可读化：只留异常类型与首段说明，避免把整段 Jackson 提示透出去。 */
  private static String jsonFailure(Throwable failure) {
    if (failure == null) {
      return "无法解析";
    }
    String message = failure.getMessage() == null ? "" : failure.getMessage();
    int cut = message.indexOf('\n');
    String first = cut < 0 ? message : message.substring(0, cut);
    String text = first.replaceAll("[\r\n]", "_").strip();
    if (text.isEmpty()) {
      text = failure.getClass().getSimpleName();
    }
    return bound(text);
  }

  /** 单行化 + 截断（CRLF 净化保持字面量形态：findsecbugs 只认 replaceAll 写法）。 */
  private static String bound(String value) {
    String text = value == null ? "" : value.replaceAll("[\r\n]", "_");
    if (text.length() > MAX_ERROR_CHARS) {
      return text.substring(0, MAX_ERROR_CHARS);
    }
    return text;
  }

  /** JSON Pointer 段首字符：字母或下划线。 */
  private static boolean isIdentifierStart(char ch) {
    return Character.isLetter(ch) || ch == UNDERSCORE;
  }

  /** JSON Pointer 段后续字符：字母、数字或下划线。 */
  private static boolean isIdentifierPart(char ch) {
    return Character.isLetterOrDigit(ch) || ch == UNDERSCORE;
  }

  private static String compact(String value) {
    String text = bound(value == null ? "" : value.strip());
    if (text.length() > SNIPPET_LIMIT) {
      return text.substring(0, SNIPPET_LIMIT) + "…";
    }
    return text;
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /**
   * 一层外层 Markdown 围栏的剥离结果（research R-04：线性扫描，无正则）。
   *
   * @param fenced 是否确实剥掉了围栏
   * @param text 参与解析的文本
   */
  record FenceText(boolean fenced, String text) {

    private static final String FENCE = "```";
    private static final char BOM = '\uFEFF';

    /** 剥掉一层 {@code ```}/{@code ```json} 包裹；不是「恰好一层且无残余」时原样返回。 */
    static FenceText of(String raw) {
      if (raw == null) {
        return new FenceText(false, null);
      }
      String trimmed = raw.strip();
      if (!trimmed.isEmpty() && trimmed.charAt(0) == BOM) {
        trimmed = trimmed.substring(1).strip();
      }
      if (!trimmed.startsWith(FENCE)) {
        return new FenceText(false, trimmed);
      }
      int lineEnd = trimmed.indexOf('\n');
      if (lineEnd < 0) {
        return new FenceText(false, trimmed);
      }
      String openingLine = trimmed.substring(FENCE.length(), lineEnd).strip();
      if (!openingLine.isEmpty() && !isJsonLanguageTag(openingLine)) {
        // ```text / ```diff 等不是 JSON 围栏：不剥，按非法 JSON 处理。
        return new FenceText(false, trimmed);
      }
      int bodyStart = lineEnd + 1;
      // 闭合围栏必须是独立成行的 ```（可带缩进），体内的 ```（例如 JSON 字符串值）不算闭合。
      int cursor = bodyStart;
      while (cursor <= trimmed.length()) {
        int next = trimmed.indexOf('\n', cursor);
        int end = next < 0 ? trimmed.length() : next;
        if (FENCE.equals(trimmed.substring(cursor, end).strip())) {
          String after = next < 0 ? "" : trimmed.substring(next + 1).strip();
          if (!after.isEmpty()) {
            // 只允许「唯一一层」：闭合围栏之后不得再来一段内容或第二组围栏。
            return new FenceText(false, trimmed);
          }
          return new FenceText(true, trimmed.substring(bodyStart, cursor).strip());
        }
        if (next < 0) {
          break;
        }
        cursor = next + 1;
      }
      return new FenceText(false, trimmed);
    }

    /** 围栏语言标记：{@code json}（大小写不敏感）或带 {@code javascript}/{@code jsonschema} 变体。 */
    private static boolean isJsonLanguageTag(String tag) {
      String lower = asciiLower(tag);
      return "json".equals(lower) || "json5".equals(lower) || "jsonc".equals(lower);
    }

    /** ASCII 小写化：char 循环，不用 {@code toLowerCase(Locale.ROOT)}（SpotBugs IMPROPER_UNICODE）。 */
    private static String asciiLower(String value) {
      StringBuilder lowered = new StringBuilder(value.length());
      for (int index = 0; index < value.length(); index++) {
        char current = value.charAt(index);
        lowered.append(current >= 'A' && current <= 'Z' ? (char) (current + ('a' - 'A')) : current);
      }
      return lowered.toString();
    }
  }

  /** 供测试与诊断读取的元 Schema IRI（避免测试里再写一遍字面量）。 */
  public static String metaSchemaIri() {
    return META_SCHEMA_IRI;
  }

  /** 内置 Schema 资源在 classpath 中的根（目录约定单点）。 */
  static final String CLASSPATH_ROOT = "/schemas/qa/";

  /** 只读常量视图：资源名 → classpath 路径。 */
  static Map<String, String> classpathLayout() {
    return Map.of(
        "qa.test_plan.v1", CLASSPATH_ROOT + "qa.test_plan.v1.schema.json",
        "qa.test_cases.v1", CLASSPATH_ROOT + "qa.test_cases.v1.schema.json",
        "qa.failure_triage.v1", CLASSPATH_ROOT + "qa.failure_triage.v1.schema.json",
        "qa.quality_gate.v1", CLASSPATH_ROOT + "qa.quality_gate.v1.schema.json",
        "eval.judge_score.v1", CLASSPATH_ROOT + "eval.judge_score.v1.schema.json");
  }
}
