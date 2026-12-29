package com.qualityos.knowledge.parser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 预计算 H1–H3 面包屑：整篇文档只扫一遍，分块按结束行取用。 */
final class PrdBreadcrumbs {

  static final int MAX_LEVEL = 3;
  private static final String SEPARATOR = " > ";
  private static final char HEADING = '#';

  private PrdBreadcrumbs() {}

  static Map<Integer, String> pathsForLines(String text, List<Integer> endLines) {
    if (endLines == null || endLines.isEmpty()) {
      return Map.of();
    }
    List<Integer> targets =
        endLines.stream().filter(line -> line != null && line >= 1).distinct().sorted().toList();
    if (targets.isEmpty()) {
      return Map.of();
    }
    if (text == null || text.isBlank()) {
      Map<Integer, String> blank = new HashMap<>(Math.max(1, targets.size() * 2));
      for (Integer target : targets) {
        blank.put(target, "");
      }
      return Map.copyOf(blank);
    }
    String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
    String[] lines = normalized.split("\n");
    int maxTarget = targets.get(targets.size() - 1);
    int limit = Math.min(lines.length, maxTarget);
    List<String> stack = new ArrayList<>();
    Map<Integer, String> result = new HashMap<>(Math.max(1, targets.size() * 2));
    int processed = 0;
    int targetIndex = 0;
    while (targetIndex < targets.size()) {
      int target = targets.get(targetIndex);
      int upto = Math.min(limit, target);
      while (processed < upto) {
        Heading heading = heading(lines[processed]);
        if (heading != null) {
          while (stack.size() >= heading.level) {
            stack.remove(stack.size() - 1);
          }
          stack.add(heading.text);
        }
        processed++;
      }
      String path = stack.isEmpty() ? "" : String.join(SEPARATOR, stack);
      while (targetIndex < targets.size() && targets.get(targetIndex) <= target) {
        result.put(targets.get(targetIndex), path);
        targetIndex++;
      }
    }
    return Map.copyOf(result);
  }

  static String pathThrough(String text, int endLine) {
    if (text == null || text.isBlank() || endLine < 1) {
      return "";
    }
    return pathsForLines(text, List.of(endLine)).getOrDefault(endLine, "");
  }

  private static Heading heading(String line) {
    String value = line == null ? "" : line.strip();
    int level = 0;
    while (level < value.length() && value.charAt(level) == HEADING) {
      level++;
    }
    if (level < 1 || level > MAX_LEVEL) {
      return null;
    }
    if (level >= value.length() || !Character.isWhitespace(value.charAt(level))) {
      return null;
    }
    String text = value.substring(level).trim();
    if (text.isEmpty()) {
      return null;
    }
    return new Heading(level, text);
  }

  private record Heading(int level, String text) {}
}
