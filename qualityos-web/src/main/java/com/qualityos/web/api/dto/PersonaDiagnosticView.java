package com.qualityos.web.api.dto;

import com.qualityos.persona.PersonaDiagnostic;

/** 坏文件隔离诊断；不包含绝对路径。 */
public record PersonaDiagnosticView(String id, String code, String message) {

  public static PersonaDiagnosticView from(PersonaDiagnostic diagnostic) {
    return new PersonaDiagnosticView(diagnostic.id(), diagnostic.code(), diagnostic.message());
  }
}
