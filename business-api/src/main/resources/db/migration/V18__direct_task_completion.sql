ALTER TABLE task_submission
    DROP FOREIGN KEY fk_submission_reviewer,
    DROP CHECK chk_submission_status,
    DROP CHECK chk_submission_snapshots,
    DROP CHECK chk_submission_ended,
    MODIFY COLUMN reviewer_snapshot_member_id BIGINT NULL,
    ADD CONSTRAINT fk_submission_optional_reviewer FOREIGN KEY (project_id, reviewer_snapshot_member_id)
        REFERENCES project_member (project_id, id),
    ADD CONSTRAINT chk_submission_status_v18 CHECK (status IN
        ('PENDING','APPROVED','RETURNED','WITHDRAWN','INVALIDATED','COMPLETED')),
    ADD CONSTRAINT chk_submission_snapshots_v18 CHECK (
        submitted_by_member_id = assignee_snapshot_member_id AND
        ((status = 'COMPLETED' AND reviewer_snapshot_member_id IS NULL)
         OR (status <> 'COMPLETED' AND reviewer_snapshot_member_id IS NOT NULL
             AND assignee_snapshot_member_id <> reviewer_snapshot_member_id))
    ),
    ADD CONSTRAINT chk_submission_ended_v18 CHECK (
        (status = 'PENDING' AND ended_at IS NULL AND ended_by_member_id IS NULL AND end_reason IS NULL)
        OR (status IN ('APPROVED','RETURNED','COMPLETED') AND ended_at IS NOT NULL
            AND ended_by_member_id IS NOT NULL AND end_reason IS NULL)
        OR (status IN ('WITHDRAWN','INVALIDATED') AND ended_at IS NOT NULL AND ended_by_member_id IS NOT NULL
            AND end_reason IS NOT NULL AND CHAR_LENGTH(TRIM(end_reason)) > 0)
    );
