package com.qualityos.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.qualityos.core.workflow.WorkflowNodeSpec;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.util.ArrayList;
import java.util.List;

/**
 * 只读 JSON 路径谓词。支持 {@code == != > >= < <= in && ||}，不使用 SpEL 或脚本引擎。
 *
 * <p>路径缺失视为假；条件门没有命中分支且没有 {@code defaultTarget} 时失败。
 */
public final class ConditionExpressionEvaluator {

  /** 条件求值失败时的稳定原因。 */
  public static final String EVAL_ERROR = "CONDITION_EVAL_ERROR";

  /** 选择条件门的下一节点。 */
  public String select(WorkflowNodeSpec gate, JsonNode input) {
    JsonNode root = input == null ? MissingNode.getInstance() : input;
    for (WorkflowNodeSpec.Case branch : gate.cases()) {
      if (evaluate(branch.when(), root)) {
        return branch.target();
      }
    }
    if (gate.defaultTarget() != null && !gate.defaultTarget().isBlank()) {
      return gate.defaultTarget();
    }
    throw new WorkflowValidationException(EVAL_ERROR + ": 条件未命中且没有 defaultTarget");
  }

  /** 对一份 JSON 求布尔值。空白表达式为假。 */
  public boolean evaluate(String expression, JsonNode root) {
    if (expression == null || expression.isBlank()) {
      return false;
    }
    Parser parser = new Parser(expression, root == null ? MissingNode.getInstance() : root);
    boolean value = parser.parseOr();
    parser.skipSpace();
    if (parser.remaining()) {
      throw new WorkflowValidationException(EVAL_ERROR + ": 表达式没有结束");
    }
    return value;
  }

  private static final class Parser {
    private static final String OR = "||";
    private static final String AND = "&&";
    private static final String GE = ">=";
    private static final String LE = "<=";
    private static final String EQ = "==";
    private static final String NE = "!=";
    private static final String GT = ">";
    private static final String LT = "<";
    private static final String IN = "in";
    private static final String TRUE_WORD = "true";
    private static final String FALSE_WORD = "false";
    private static final String NULL_WORD = "null";

    private final String text;
    private final JsonNode root;
    private int index;

    private Parser(String text, JsonNode root) {
      this.text = text;
      this.root = root;
    }

    private boolean parseOr() {
      boolean value = parseAnd();
      while (consume(OR)) {
        boolean right = parseAnd();
        value = value || right;
      }
      return value;
    }

    private boolean parseAnd() {
      boolean value = parseComparison();
      while (consume(AND)) {
        boolean right = parseComparison();
        value = value && right;
      }
      return value;
    }

    private boolean parseComparison() {
      Value left = parsePrimary();
      skipSpace();
      String operator = readOperator();
      if (operator == null) {
        return truthy(left);
      }
      Value right = parsePrimary();
      return compare(left, operator, right);
    }

    private Value parsePrimary() {
      skipSpace();
      if (seesDollar()) {
        return path();
      }
      if (seesQuote()) {
        return Value.of(text());
      }
      if (consumeWord(TRUE_WORD)) {
        return Value.of(Boolean.TRUE);
      }
      if (consumeWord(FALSE_WORD)) {
        return Value.of(Boolean.FALSE);
      }
      if (consumeWord(NULL_WORD)) {
        return Value.of(null);
      }
      if (isNumberStart(peek())) {
        return Value.of(number());
      }
      if (seesListOpen()) {
        return Value.of(list());
      }
      throw new WorkflowValidationException(EVAL_ERROR + ": 无法解析条件");
    }

    private List<Object> list() {
      expect('[');
      List<Object> items = new ArrayList<>();
      skipSpace();
      if (listHasItems()) {
        while (remaining()) {
          Value item = parsePrimary();
          items.add(item.value);
          if (!consume(",")) {
            break;
          }
        }
      }
      expect(']');
      return items;
    }

    private Value path() {
      expect('$');
      JsonNode current = root;
      while (true) {
        if (consume(".")) {
          String field = ident();
          if (current == null || current.isMissingNode() || current.isNull()) {
            current = MissingNode.getInstance();
          } else {
            current = current.path(field);
          }
          continue;
        }
        if (peek() == '[') {
          expect('[');
          int at = (int) number();
          expect(']');
          if (current == null || !current.isArray() || at < 0 || at >= current.size()) {
            current = MissingNode.getInstance();
          } else {
            current = current.get(at);
          }
          continue;
        }
        break;
      }
      if (current == null || current.isMissingNode()) {
        return Value.absent();
      }
      if (current.isNull()) {
        return Value.of(null);
      }
      if (current.isBoolean()) {
        return Value.of(current.booleanValue());
      }
      if (current.isNumber()) {
        return Value.of(current.numberValue());
      }
      return Value.of(current.asText());
    }

    private String readOperator() {
      if (consume(GE)) {
        return GE;
      }
      if (consume(LE)) {
        return LE;
      }
      if (consume(EQ)) {
        return EQ;
      }
      if (consume(NE)) {
        return NE;
      }
      if (consume(GT)) {
        return GT;
      }
      if (consume(LT)) {
        return LT;
      }
      if (consumeWord(IN)) {
        return IN;
      }
      return null;
    }

    private boolean compare(Value left, String operator, Value right) {
      if (IN.equals(operator)) {
        return in(left, right);
      }
      if (EQ.equals(operator)) {
        return equals(left, right);
      }
      if (NE.equals(operator)) {
        return !equals(left, right);
      }
      if (left.missing || right.missing || left.value == null || right.value == null) {
        return false;
      }
      Double l = asNumber(left.value);
      Double r = asNumber(right.value);
      if (l == null || r == null) {
        return false;
      }
      int sign = Double.compare(l, r);
      if (GT.equals(operator)) {
        return sign > 0;
      }
      if (GE.equals(operator)) {
        return sign >= 0;
      }
      if (LT.equals(operator)) {
        return sign < 0;
      }
      return sign <= 0;
    }

    private boolean equals(Value left, Value right) {
      if (left.missing && right.value == null && !right.missing) {
        return true;
      }
      if (right.missing && left.value == null && !left.missing) {
        return true;
      }
      if (left.missing || right.missing) {
        return false;
      }
      if (left.value == null || right.value == null) {
        return left.value == null && right.value == null;
      }
      Double l = asNumber(left.value);
      Double r = asNumber(right.value);
      if (l != null && r != null) {
        return Double.compare(l, r) == 0;
      }
      return String.valueOf(left.value).equals(String.valueOf(right.value));
    }

    private boolean in(Value left, Value right) {
      if (!(right.value instanceof List<?> list)) {
        throw new WorkflowValidationException(EVAL_ERROR + ": in 的右侧必须是列表");
      }
      for (Object item : list) {
        if (equals(left, Value.of(item))) {
          return true;
        }
      }
      return false;
    }

    private boolean truthy(Value value) {
      if (value.missing || value.value == null) {
        return false;
      }
      if (value.value instanceof Boolean flag) {
        return flag;
      }
      if (value.value instanceof String text) {
        return !text.isEmpty();
      }
      if (value.value instanceof Number number) {
        return number.doubleValue() != 0.0d;
      }
      return true;
    }

    private String ident() {
      skipSpace();
      int start = index;
      while (index < text.length()) {
        char ch = text.charAt(index);
        if (isIdent(ch)) {
          index++;
        } else {
          break;
        }
      }
      if (start == index) {
        throw new WorkflowValidationException(EVAL_ERROR + ": 路径缺少字段名");
      }
      return text.substring(start, index);
    }

    private String text() {
      expect('"');
      StringBuilder builder = new StringBuilder();
      while (index < text.length()) {
        char ch = text.charAt(index);
        index++;
        if (ch == '"') {
          return builder.toString();
        }
        if (ch == '\\') {
          if (index >= text.length()) {
            break;
          }
          builder.append(text.charAt(index));
          index++;
        } else {
          builder.append(ch);
        }
      }
      throw new WorkflowValidationException(EVAL_ERROR + ": 字符串没有结束");
    }

    private boolean seesDollar() {
      return peek() == '$';
    }

    private boolean seesQuote() {
      return peek() == '"';
    }

    private boolean seesListOpen() {
      return peek() == '[';
    }

    private boolean listHasItems() {
      return peek() != ']';
    }

    private boolean seesMinus() {
      return peek() == '-';
    }

    private double number() {
      skipSpace();
      int start = index;
      if (seesMinus()) {
        index++;
      }
      while (index < text.length()) {
        char ch = text.charAt(index);
        if (isDigit(ch) || isDot(ch)) {
          index++;
        } else {
          break;
        }
      }
      try {
        return Double.parseDouble(text.substring(start, index));
      } catch (NumberFormatException failure) {
        throw new WorkflowValidationException(EVAL_ERROR + ": 数字非法");
      }
    }

    private boolean consume(String token) {
      skipSpace();
      if (text.startsWith(token, index)) {
        index += token.length();
        return true;
      }
      return false;
    }

    private boolean consumeWord(String word) {
      skipSpace();
      if (!text.startsWith(word, index)) {
        return false;
      }
      int end = index + word.length();
      if (end < text.length() && isIdent(text.charAt(end))) {
        return false;
      }
      index = end;
      return true;
    }

    private void expect(char ch) {
      skipSpace();
      if (peek() != ch) {
        throw new WorkflowValidationException(EVAL_ERROR + ": 缺少符号");
      }
      index++;
    }

    private void skipSpace() {
      while (index < text.length()) {
        if (!isSpace(text.charAt(index))) {
          break;
        }
        index++;
      }
    }

    private boolean remaining() {
      return index < text.length();
    }

    private char peek() {
      if (index >= text.length()) {
        return '\0';
      }
      return text.charAt(index);
    }

    private static boolean isIdent(char ch) {
      boolean lower = ch >= 'a' && ch <= 'z';
      boolean upper = ch >= 'A' && ch <= 'Z';
      return lower || upper || isDigit(ch) || ch == '_';
    }

    private static boolean isDigit(char ch) {
      return ch >= '0' && ch <= '9';
    }

    private static boolean isDot(char ch) {
      return ch == '.';
    }

    private static boolean isNumberStart(char ch) {
      return ch == '-' || isDigit(ch);
    }

    private static boolean isSpace(char ch) {
      return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r';
    }

    private static Double asNumber(Object value) {
      if (value instanceof Number number) {
        return number.doubleValue();
      }
      if (value instanceof String raw) {
        try {
          return Double.parseDouble(raw);
        } catch (NumberFormatException failure) {
          return null;
        }
      }
      return null;
    }
  }

  private record Value(boolean missing, Object value) {
    private static Value absent() {
      return new Value(true, null);
    }

    private static Value of(Object value) {
      return new Value(false, value);
    }
  }
}
