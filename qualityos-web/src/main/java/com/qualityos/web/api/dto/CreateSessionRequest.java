package com.qualityos.web.api.dto;

/**
 * 建会话请求（26 节 / PRD-Q02）：{@code profile} 必填，{@code userId} 缺省 {@code anonymous}。
 *
 * <p>不接收 {@code channel}：Web 入口固定为 {@code web}，允许覆盖会让同一用户在不同入口间产生互不相认的会话。 {@code newConversation} 为
 * true 时显式新开一条；缺省时走使用面默认（活动的粘性会话接着用，已归档则另开）。{@code projectId} / {@code env} 可选，与请求头同时出现且冲突时返回 400。
 */
public record CreateSessionRequest(
    String profile, String userId, Boolean newConversation, String projectId, String env) {

  /** 26 节既有 3 参构造兼容。 */
  public CreateSessionRequest(String profile, String userId, Boolean newConversation) {
    this(profile, userId, newConversation, null, null);
  }
}
