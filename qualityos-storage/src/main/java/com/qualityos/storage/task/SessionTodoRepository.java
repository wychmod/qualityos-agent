package com.qualityos.storage.task;

import org.springframework.data.jpa.repository.JpaRepository;

/** session_todos 仓储（024）。 */
public interface SessionTodoRepository extends JpaRepository<SessionTodoEntity, String> {}
