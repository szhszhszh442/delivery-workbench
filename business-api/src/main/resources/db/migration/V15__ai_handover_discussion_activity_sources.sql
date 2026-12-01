ALTER TABLE activity_event
    ADD UNIQUE KEY uq_activity_entity (project_id, entity_type, entity_id, id);

ALTER TABLE ai_source
    DROP CHECK chk_ai_source_payload,
    ADD COLUMN related_task_id BIGINT NULL,
    ADD COLUMN comment_id BIGINT NULL,
    ADD COLUMN comment_revision_id BIGINT NULL,
    ADD COLUMN comment_head_revision_id BIGINT NULL,
    ADD COLUMN activity_event_id BIGINT NULL,
    ADD COLUMN activity_entity_type VARCHAR(32) COLLATE utf8mb4_bin NULL,
    ADD CONSTRAINT fk_ai_source_comment FOREIGN KEY (project_id, related_task_id, comment_id)
        REFERENCES discussion_comment (project_id, task_id, id),
    ADD CONSTRAINT fk_ai_source_comment_revision FOREIGN KEY (project_id, comment_id, comment_revision_id)
        REFERENCES comment_revision (project_id, comment_id, id),
    ADD CONSTRAINT fk_ai_source_comment_head FOREIGN KEY (project_id, comment_id, comment_head_revision_id)
        REFERENCES comment_revision (project_id, comment_id, id),
    ADD CONSTRAINT fk_ai_source_activity FOREIGN KEY (project_id, activity_entity_type, related_task_id, activity_event_id)
        REFERENCES activity_event (project_id, entity_type, entity_id, id),
    ADD CONSTRAINT chk_ai_source_payload CHECK (
        ((document_id IS NOT NULL) + (task_id IS NOT NULL) + (comment_id IS NOT NULL) + (activity_event_id IS NOT NULL)) = 1
        AND ((document_id IS NULL AND revision_id IS NULL AND head_revision_id IS NULL)
            OR (document_id IS NOT NULL AND revision_id IS NOT NULL AND head_revision_id IS NOT NULL))
        AND ((task_id IS NULL AND task_version IS NULL)
            OR (task_id IS NOT NULL AND task_version IS NOT NULL AND task_version > 0 AND ordinal_no = 1))
        AND ((comment_id IS NULL AND comment_revision_id IS NULL AND comment_head_revision_id IS NULL)
            OR (comment_id IS NOT NULL AND comment_revision_id IS NOT NULL AND comment_head_revision_id IS NOT NULL))
        AND ((activity_event_id IS NULL AND activity_entity_type IS NULL)
            OR (activity_event_id IS NOT NULL AND activity_entity_type IS NOT NULL AND activity_entity_type = 'TASK'))
        AND ((comment_id IS NULL AND activity_event_id IS NULL AND related_task_id IS NULL)
            OR (related_task_id IS NOT NULL AND (comment_id IS NOT NULL OR activity_event_id IS NOT NULL))));
