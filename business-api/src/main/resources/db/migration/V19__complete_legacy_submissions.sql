ALTER TABLE task_submission
    DROP CHECK chk_submission_snapshots_v18,
    ADD CONSTRAINT chk_submission_snapshots_v19 CHECK (
        submitted_by_member_id = assignee_snapshot_member_id AND
        ((status = 'COMPLETED' AND (reviewer_snapshot_member_id IS NULL
            OR assignee_snapshot_member_id <> reviewer_snapshot_member_id))
         OR (status <> 'COMPLETED' AND reviewer_snapshot_member_id IS NOT NULL
             AND assignee_snapshot_member_id <> reviewer_snapshot_member_id))
    );
