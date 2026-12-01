ALTER TABLE ai_generation
    DROP CHECK chk_ai_generation_kind,
    ADD COLUMN target_task_id BIGINT NULL,
    ADD CONSTRAINT fk_ai_generation_target FOREIGN KEY (project_id, target_task_id)
        REFERENCES task (project_id, id),
    ADD CONSTRAINT chk_ai_generation_kind CHECK (
        (kind = 'TASK_BREAKDOWN' AND target_task_id IS NULL) OR (kind = 'HANDOVER' AND target_task_id IS NOT NULL));

ALTER TABLE ai_source
    MODIFY COLUMN document_id BIGINT NULL,
    MODIFY COLUMN revision_id BIGINT NULL,
    MODIFY COLUMN head_revision_id BIGINT NULL,
    ADD COLUMN task_id BIGINT NULL,
    ADD COLUMN task_version INT NULL,
    ADD CONSTRAINT fk_ai_source_task FOREIGN KEY (project_id, task_id) REFERENCES task (project_id, id),
    ADD CONSTRAINT chk_ai_source_payload CHECK (
        (document_id IS NOT NULL AND revision_id IS NOT NULL AND head_revision_id IS NOT NULL
            AND task_id IS NULL AND task_version IS NULL)
        OR (document_id IS NULL AND revision_id IS NULL AND head_revision_id IS NULL
            AND task_id IS NOT NULL AND task_version IS NOT NULL AND task_version > 0 AND ordinal_no = 1));

ALTER TABLE task_document_reference
    DROP CHECK chk_task_document_reference_purpose,
    ADD CONSTRAINT chk_task_document_reference_purpose CHECK (purpose IN ('BASIS','PLAN','DELIVERY','HANDOVER'));

CREATE TABLE ai_note_publication (
    project_id BIGINT NOT NULL,
    draft_id BIGINT NOT NULL,
    adoption_id BIGINT NOT NULL,
    draft_item_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL,
    document_revision_id BIGINT NOT NULL,
    PRIMARY KEY (draft_id),
    UNIQUE KEY uq_ai_note_publication_item (draft_item_id),
    UNIQUE KEY uq_ai_note_publication_revision (document_revision_id),
    CONSTRAINT fk_ai_note_publication_adoption FOREIGN KEY (project_id, draft_id, adoption_id)
        REFERENCES ai_adoption (project_id, draft_id, id),
    CONSTRAINT fk_ai_note_publication_item FOREIGN KEY (project_id, draft_id, draft_item_id)
        REFERENCES ai_draft_item (project_id, draft_id, id),
    CONSTRAINT fk_ai_note_publication_task FOREIGN KEY (project_id, task_id) REFERENCES task (project_id, id),
    CONSTRAINT fk_ai_note_publication_revision FOREIGN KEY (project_id, document_id, document_revision_id)
        REFERENCES document_revision (project_id, document_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
