CREATE TABLE task_document_reference (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    document_revision_id BIGINT NOT NULL,
    purpose VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    created_by_member_id BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_task_document_revision_purpose (task_id, document_revision_id, purpose),
    KEY idx_task_document_reference_task (project_id, task_id, id),
    KEY idx_task_document_reference_revision (project_id, document_revision_id),
    CONSTRAINT fk_task_document_reference_task FOREIGN KEY (project_id, task_id)
        REFERENCES task (project_id, id),
    CONSTRAINT fk_task_document_reference_revision FOREIGN KEY (project_id, document_revision_id)
        REFERENCES document_revision (project_id, id),
    CONSTRAINT fk_task_document_reference_creator FOREIGN KEY (project_id, created_by_member_id)
        REFERENCES project_member (project_id, id),
    CONSTRAINT chk_task_document_reference_purpose CHECK (purpose IN ('BASIS','PLAN','DELIVERY')),
    CONSTRAINT chk_task_document_reference_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
