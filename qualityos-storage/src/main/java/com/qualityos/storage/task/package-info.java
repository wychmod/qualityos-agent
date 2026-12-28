/**
 * 会话任务清单与共享团队任务的 JPA 适配（024-persistent-team-tasks）。
 *
 * <p>契约在 {@code qualityos-core} 的 {@code com.qualityos.core.task} 包：{@code SessionTodoStore}、{@code
 * TeamTaskStore}。 本包只放实现与表映射，表结构唯一权威是 Flyway 双轨 V13。{@code session_todos} 与共享任务三张表物理隔离， 写入路径互不触碰。
 */
package com.qualityos.storage.task;
