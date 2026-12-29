package com.qualityos.knowledge.parser;

import java.util.ArrayList;
import java.util.List;

/** 从文档开头走到指定行，收集 H1–H3 面包屑。 */
final class PrdBreadcrumbs {

  static final int MAX_LEVEL = 3;
  private static final String SEPARATOR = " > ";
  private static final char HEADING = '#';

  private PrdBreadcrumbs() {}

  static String pathThrough(String text, int endLine) {
    if (text == null || text.isBlank() || endLine < 1) {
      return "";
    }
    String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
    String[] lines = normalized.split("\n");
    int last = Math.min(lines.length, endLine);
    List<String> stack = new ArrayList<>();
    for (int index = 0; index < last; index++) {
      Heading heading = heading(lines[index]);
      if (heading == null) {
        continue;
      }
      while (stack.size() >= heading.level) {
        stack.remove(stack.size() - 1);
      }
      stack.add(heading.text);
    }
    return String.join(SEPARATOR, stack);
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
