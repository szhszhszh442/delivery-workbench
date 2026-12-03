ALTER TABLE task_blocker
    ADD INDEX idx_task_blocker_overview (project_id, status, severity, id, task_id),
    ALGORITHM=INPLACE, LOCK=NONE;
