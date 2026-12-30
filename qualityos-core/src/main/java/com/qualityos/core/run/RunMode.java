package com.qualityos.core.run;

/** 运行模式。{@code EVAL} 与试跑一样禁止真实外发和隐式记忆写入。 */
public enum RunMode {
  NORMAL,
  PREFLIGHT,
  EVAL
}
