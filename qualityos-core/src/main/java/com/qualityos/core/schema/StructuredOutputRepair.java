package com.qualityos.core.schema;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次结构化输出纠偏所需的全部反馈（FR-004）：上一次的非法草稿、精确字段路径清单与轮次。
 *
 * <p><b>只活在这一次运行里</b>：本对象挂在 {@code RunContext} 上，由 {@code ReActLoop} 在纠偏轮前置入、校验通过后立即清空。非法草稿
 * 因此永远不会进入 {@code sessions.messages_json}——会话历史里只留「模型请求工具 → 工具结果 → 最终合规 JSON」这三类真实记录。
 *
 * <p><b>有界</b>：草稿最多保留 {@value #MAX_DRAFT_CHARS} 字符、错误最多 {@value #MAX_ERRORS} 条且每条最多 {@value
 * #MAX_ERROR_CHARS} 字符。模型输出不受信，不限长就等于允许它把纠偏提示词撑爆。
 *
 * @param invalidDraft 上一次未通过校验的原始输出（已截断）
 * @param errors 字段路径级错误清单（已去重、限条数、CRLF 净化）
 * @param attempt 这是第几次纠偏（从 1 开始）
 * @param maxAttempts 本次运行允许的纠偏轮数上限
 */
public record StructuredOutputRepair(
    String invalidDraft, List<String> errors, int attempt, int maxAttempts) {

  /** 草稿保留上限：够模型认出自己写了什么，又不至于占满窗口。 */
  public static final int MAX_DRAFT_CHARS = 4_000;

  /** 错误条数上限（与 {@link StructuredOutputValidator} 的报告上限同量级）。 */
  public static final int MAX_ERRORS = 20;

  /** 单条错误上限。 */
  public static final int MAX_ERROR_CHARS = 300;

  public StructuredOutputRepair {
    invalidDraft = bound(invalidDraft, MAX_DRAFT_CHARS);
    errors = briefErrors(errors);
    if (attempt < 1) {
      attempt = 1;
    }
    if (maxAttempts < attempt) {
      maxAttempts = attempt;
    }
  }

  /**
   * 渲染为提示词里的确定性纠偏段落。
   *
   * <p>放在系统段而不是历史里：它是一条「本轮怎么改」的指令，不是用户说过的话；不写入会话，也就不会被下一轮重复看到。
   *
   * @return 纯文本段落（以标题开始，无前导空行）
   */
  public String renderBlock() {
    StringBuilder block = new StringBuilder("## 结构化输出纠偏（第 ").append(attempt).append('/');
    block.append(maxAttempts).append(" 次）");
    block.append('\n').append("你上一次的输出不是符合 JSON Schema 的 JSON。请修正后重新给出完整 JSON（不要只给差异片段）。");
    if (!errors.isEmpty()) {
      block.append('\n').append("校验错误：");
      for (String error : errors) {
        block.append('\n').append("- ").append(error);
      }
    }
    if (!invalidDraft.isEmpty()) {
      block.append('\n').append("上一次的输出（已截断）：").append('\n').append(invalidDraft);
    }
    block.append('\n').append("重申：只输出 JSON 本身，不要 Markdown 代码围栏、不要解释文字；字段、类型与枚举必须与 Schema 完全一致。");
    return block.toString();
  }

  /**
   * 错误清单（不可变副本）。
   *
   * <p>SpotBugs 报 EI_EXPOSE_REP 属误报：紧凑构造器里的 {@code briefErrors} 已经 {@code List.copyOf}，
   * 返回的是不可变列表，调用方改不动本对象。
   */
  @Override
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "确认误报：errors 在紧凑构造器里已复制为不可变 List，返回的不是内部可变集合。")
  public List<String> errors() {
    return errors;
  }

  private static List<String> briefErrors(List<String> errors) {
    if (errors == null || errors.isEmpty()) {
      return List.of();
    }
    List<String> brief = new ArrayList<>(Math.min(errors.size(), MAX_ERRORS));
    for (String error : errors) {
      if (brief.size() >= MAX_ERRORS) {
        break;
      }
      String text = bound(error, MAX_ERROR_CHARS);
      if (!text.isEmpty() && !brief.contains(text)) {
        brief.add(text);
      }
    }
    return List.copyOf(brief);
  }

  /** 截断 + CRLF 净化（保持 replaceAll 字面量形态：findsecbugs 只认这种写法）。 */
  private static String bound(String value, int limit) {
    String text = value == null ? "" : value.replaceAll("[\r\n]", "_").strip();
    return text.length() > limit ? text.substring(0, limit) : text;
  }
}
