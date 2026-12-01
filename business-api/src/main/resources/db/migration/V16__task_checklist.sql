CREATE TABLE task_checklist_item (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    item_text VARCHAR(500) NOT NULL,
    checked BOOLEAN NOT NULL DEFAULT FALSE,
    version INT NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    KEY idx_task_checklist_task (project_id, task_id, id),
    CONSTRAINT fk_task_checklist_task FOREIGN KEY (project_id, task_id) REFERENCES task (project_id, id),
    CONSTRAINT chk_task_checklist_text CHECK (CHAR_LENGTH(TRIM(item_text)) > 0),
    CONSTRAINT chk_task_checklist_checked CHECK (checked IN (0, 1)),
    CONSTRAINT chk_task_checklist_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
