ALTER TABLE task
    ADD COLUMN cancelled_from_status VARCHAR(16) COLLATE utf8mb4_bin NULL,
    ADD COLUMN terminal_reason VARCHAR(500) NULL,
    ADD COLUMN parent_exclusion_reason VARCHAR(500) NULL,
    ADD COLUMN parent_excluded_by_member_id BIGINT NULL,
    ADD COLUMN parent_excluded_at DATETIME(3) NULL,
    ADD CONSTRAINT fk_task_parent_exclusion_member FOREIGN KEY (project_id, parent_excluded_by_member_id)
        REFERENCES project_member (project_id, id),
    ADD CONSTRAINT chk_task_cancel_details CHECK (
        (cancelled_from_status IS NULL AND terminal_reason IS NULL)
        OR (status = 'CANCELLED' AND cancelled_from_status IS NOT NULL
            AND cancelled_from_status IN ('DRAFT','READY','IN_PROGRESS','IN_REVIEW')
            AND terminal_reason IS NOT NULL AND CHAR_LENGTH(TRIM(terminal_reason)) > 0)
    ),
    ADD CONSTRAINT chk_task_parent_exclusion CHECK (
        (parent_exclusion_reason IS NULL AND parent_excluded_by_member_id IS NULL AND parent_excluded_at IS NULL)
        OR (status = 'CANCELLED' AND parent_task_id IS NOT NULL AND parent_exclusion_reason IS NOT NULL
            AND CHAR_LENGTH(TRIM(parent_exclusion_reason)) > 0
            AND parent_excluded_by_member_id IS NOT NULL AND parent_excluded_at IS NOT NULL)
    );
