package com.qualityos.storage;

/**
 * 唯一约束冲突的单一判定口径。
 *
 * <p><b>为什么不能只 catch {@code DataIntegrityViolationException}</b>：SQLite 档（sqlite-jdbc）在部分 Hibernate
 * 组合下把约束冲突包成 {@code JpaSystemException} 而不是 {@code DataIntegrityViolationException}， 两者<b>都是</b>
 * {@code DataAccessException}，但只有后者能被 {@code catch} 到子类分支。只判子类会让「唯一索引挡住了 重复写入」这条正常路径变成 500。
 *
 * <p>因此统一按「沿 cause 链找 SQL 约束异常或消息关键字」判定，与 034 的实现（{@code JpaArtifactStore}）同口径。
 */
public final class ConstraintViolations {

  private ConstraintViolations() {}

  /**
   * 这次失败是否由唯一 / 主键 / 外键约束触发。
   *
   * @param failure 待判定的异常
   * @return 命中约束冲突为 {@code true}
   */
  public static boolean isConstraintViolation(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof java.sql.SQLIntegrityConstraintViolationException
          || current instanceof org.hibernate.exception.ConstraintViolationException) {
        return true;
      }
      if (carriesConstraintKeyword(current.getMessage())) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  /** 消息里是否带标准约束关键字（拆成独立方法，避免 P3C 的「复杂条件」违规）。 */
  private static boolean carriesConstraintKeyword(String message) {
    if (message == null) {
      return false;
    }
    return message.contains("UNIQUE constraint")
        || message.contains("duplicate key")
        || message.contains("PRIMARY KEY");
  }
}
