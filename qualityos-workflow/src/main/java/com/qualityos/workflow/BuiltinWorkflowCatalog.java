package com.qualityos.workflow;

import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowStore;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** 六份内置 QA 流水线。读取时套用 SnakeYAML 炸弹限制，再交给引擎注册。 */
public final class BuiltinWorkflowCatalog {

  public static final List<String> NAMES =
      List.of(
          "PR-CaseGen",
          "PR-TestGen",
          "UI-Explore-Gen",
          "CI-Failure-Triage",
          "Auto-Heal",
          "Release-Risk-Gate");

  private static final int MAX_ALIASES = 50;
  private static final int MAX_DEPTH = 64;
  private static final int MAX_CODE_POINTS = 5 * 1024 * 1024;

  /** 读出一份模板原文，并用安全加载器确认它能解析。 */
  public String document(String name) {
    String path = "/workflows/builtin/" + name + ".yaml";
    String text;
    try (InputStream input = BuiltinWorkflowCatalog.class.getResourceAsStream(path)) {
      if (input == null) {
        throw new WorkflowValidationException("缺少内置工作流 " + name);
      }
      text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException failure) {
      throw new WorkflowValidationException("无法读取内置工作流 " + name);
    }
    parseLimited(text, name);
    return text;
  }

  /** 尚未存在的内置模板写入存储。已有同名行则跳过。 */
  public void install(WorkflowEngine engine, WorkflowStore store) {
    for (String name : NAMES) {
      if (store.findDefinition(WorkflowDocuments.BUILTIN_PROJECT, name).isPresent()) {
        continue;
      }
      engine.register(WorkflowDocuments.BUILTIN_PROJECT, document(name), false);
    }
  }

  private static void parseLimited(String text, String name) {
    LoaderOptions options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setAllowRecursiveKeys(false);
    options.setMaxAliasesForCollections(MAX_ALIASES);
    options.setNestingDepthLimit(MAX_DEPTH);
    options.setCodePointLimit(MAX_CODE_POINTS);
    try {
      new Yaml(new SafeConstructor(options)).load(text);
    } catch (YAMLException failure) {
      throw new WorkflowValidationException("内置工作流无法解析: " + name);
    }
  }
}
