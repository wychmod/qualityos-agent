-- Q01: 移除与测开主平台冲突的团队任务看板表，保留 session_todos 单会话任务清单。
DROP TABLE IF EXISTS team_task_audit;
DROP TABLE IF EXISTS team_task_dependencies;
DROP TABLE IF EXISTS team_tasks;
