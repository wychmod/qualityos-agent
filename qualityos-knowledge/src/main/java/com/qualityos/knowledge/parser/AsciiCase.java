package com.qualityos.knowledge.parser;

/** ASCII 大小写转换。新代码不用 {@code Locale.ROOT} 的 {@code toLowerCase}。 */
final class AsciiCase {

  private AsciiCase() {}

  static String upper(String value) {
    if (value == null || value.isEmpty()) {
      return "";
    }
    StringBuilder out = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current >= 'a' && current <= 'z') {
        out.append((char) (current - 'a' + 'A'));
      } else {
        out.append(current);
      }
    }
    return out.toString();
  }

  static boolean same(String value, String expectedUpper) {
    return upper(value).equals(expectedUpper);
  }
}
