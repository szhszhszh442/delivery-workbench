CREATE TABLE task_blocker (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    severity VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    created_by_member_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    resolved_by_member_id BIGINT NULL,
    resolved_at DATETIME(3) NULL,
    resolution VARCHAR(500) NULL,
    version INT NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    KEY idx_task_blocker_gate (project_id, task_id, status, severity, id),
    CONSTRAINT fk_task_blocker_task FOREIGN KEY (project_id, task_id)
        REFERENCES task (project_id, id),
    CONSTRAINT fk_task_blocker_creator FOREIGN KEY (project_id, created_by_member_id)
        REFERENCES project_member (project_id, id),
    CONSTRAINT fk_task_blocker_resolver FOREIGN KEY (project_id, resolved_by_member_id)
        REFERENCES project_member (project_id, id),
    CONSTRAINT chk_task_blocker_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    CONSTRAINT chk_task_blocker_severity CHECK (severity = 'HARD'),
    CONSTRAINT chk_task_blocker_resolution CHECK (
        (status = 'OPEN' AND resolved_by_member_id IS NULL AND resolved_at IS NULL AND resolution IS NULL)
        OR (status = 'RESOLVED' AND resolved_by_member_id IS NOT NULL AND resolved_at IS NOT NULL
            AND resolution IS NOT NULL AND CHAR_LENGTH(TRIM(resolution)) > 0)
    ),
    CONSTRAINT chk_task_blocker_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
