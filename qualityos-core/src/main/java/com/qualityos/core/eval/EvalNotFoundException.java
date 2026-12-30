package com.qualityos.core.eval;

/** 评测集或评测运行不存在。Web 层映射为 404。 */
public final class EvalNotFoundException extends RuntimeException {

  public EvalNotFoundException(String message) {
    super(message);
  }
}
