package com.qualityos.tool.mcp;

/** 一条契约违规。 */
public record McpContractViolation(
    String ruleId, String toolName, String message, String remediation) {}
