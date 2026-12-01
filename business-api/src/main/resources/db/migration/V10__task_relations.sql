CREATE TABLE task_relation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    from_task_id BIGINT NOT NULL,
    to_task_id BIGINT NOT NULL,
    kind VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    created_by_member_id BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_task_relation (project_id, from_task_id, to_task_id, kind),
    KEY idx_task_relation_incoming (project_id, to_task_id, kind),
    CONSTRAINT fk_task_relation_from FOREIGN KEY (project_id, from_task_id)
        REFERENCES task (project_id, id),
    CONSTRAINT fk_task_relation_to FOREIGN KEY (project_id, to_task_id)
        REFERENCES task (project_id, id),
    CONSTRAINT fk_task_relation_creator FOREIGN KEY (project_id, created_by_member_id)
        REFERENCES project_member (project_id, id),
    CONSTRAINT chk_task_relation_endpoints CHECK (from_task_id <> to_task_id),
    CONSTRAINT chk_task_relation_kind CHECK (kind = 'PRECEDES'),
    CONSTRAINT chk_task_relation_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
