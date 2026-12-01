CREATE TABLE ai_generation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    requester_member_id BIGINT NOT NULL,
    kind VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    instructions TEXT NOT NULL,
    current_attempt_id BIGINT NULL,
    version INT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_ai_generation_scope (project_id, id),
    KEY idx_ai_generation_requester (project_id, requester_member_id, id),
    CONSTRAINT fk_ai_generation_requester FOREIGN KEY (project_id, requester_member_id) REFERENCES project_member (project_id, id),
    CONSTRAINT chk_ai_generation_kind CHECK (kind = 'TASK_BREAKDOWN'),
    CONSTRAINT chk_ai_generation_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_attempt (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    generation_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    status VARCHAR(20) COLLATE utf8mb4_bin NOT NULL,
    deadline_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    error_code VARCHAR(64) COLLATE utf8mb4_bin NULL,
    error_message VARCHAR(500) NULL,
    model_id VARCHAR(120) NULL,
    prompt_version VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    model_profile VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    input_tokens INT NULL,
    output_tokens INT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_ai_attempt_number (generation_id, attempt_no),
    UNIQUE KEY uq_ai_attempt_scope (project_id, generation_id, id),
    UNIQUE KEY uq_ai_attempt_project (project_id, id),
    KEY idx_ai_attempt_pending (status, deadline_at, id),
    CONSTRAINT fk_ai_attempt_generation FOREIGN KEY (project_id, generation_id) REFERENCES ai_generation (project_id, id),
    CONSTRAINT chk_ai_attempt_status CHECK (status IN ('PENDING','RUNNING','SUCCEEDED','FAILED','CANCELLED','TIMED_OUT','OUTCOME_UNKNOWN')),
    CONSTRAINT chk_ai_attempt_number CHECK (attempt_no > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE ai_generation ADD CONSTRAINT fk_ai_generation_current_attempt
    FOREIGN KEY (project_id, id, current_attempt_id) REFERENCES ai_attempt (project_id, generation_id, id);

CREATE TABLE ai_source (
    project_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    ordinal_no INT NOT NULL,
    document_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    head_revision_id BIGINT NOT NULL,
    title VARCHAR(200) NOT NULL,
    content_snapshot LONGTEXT NOT NULL,
    content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (attempt_id, ordinal_no),
    CONSTRAINT fk_ai_source_attempt FOREIGN KEY (project_id, attempt_id) REFERENCES ai_attempt (project_id, id),
    CONSTRAINT fk_ai_source_revision FOREIGN KEY (project_id, document_id, revision_id)
        REFERENCES document_revision (project_id, document_id, id),
    CONSTRAINT fk_ai_source_head FOREIGN KEY (project_id, document_id, head_revision_id)
        REFERENCES document_revision (project_id, document_id, id),
    CONSTRAINT chk_ai_source_ordinal CHECK (ordinal_no BETWEEN 1 AND 20)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_draft (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    generation_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    status VARCHAR(20) COLLATE utf8mb4_bin NOT NULL,
    original_output JSON NOT NULL,
    version INT NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_ai_draft_attempt (attempt_id),
    UNIQUE KEY uq_ai_draft_scope (project_id, id),
    CONSTRAINT fk_ai_draft_attempt FOREIGN KEY (project_id, generation_id, attempt_id)
        REFERENCES ai_attempt (project_id, generation_id, id),
    CONSTRAINT chk_ai_draft_status CHECK (status IN ('OPEN','PARTIALLY_ADOPTED','ADOPTED','DISCARDED')),
    CONSTRAINT chk_ai_draft_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_draft_item (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    draft_id BIGINT NOT NULL,
    item_key VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    origin_key VARCHAR(64) COLLATE utf8mb4_bin NULL,
    parent_item_key VARCHAR(64) COLLATE utf8mb4_bin NULL,
    position INT NOT NULL,
    content JSON NOT NULL,
    source_refs JSON NOT NULL,
    status VARCHAR(16) COLLATE utf8mb4_bin NOT NULL,
    human_modified BOOLEAN NOT NULL DEFAULT FALSE,
    edited_by_member_id BIGINT NULL,
    edited_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_ai_draft_item_key (draft_id, item_key),
    UNIQUE KEY uq_ai_draft_item_scope (project_id, draft_id, id),
    CONSTRAINT fk_ai_draft_item_draft FOREIGN KEY (project_id, draft_id) REFERENCES ai_draft (project_id, id),
    CONSTRAINT fk_ai_draft_item_editor FOREIGN KEY (project_id, edited_by_member_id) REFERENCES project_member (project_id, id),
    CONSTRAINT chk_ai_draft_item_status CHECK (status IN ('AVAILABLE','ADOPTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_adoption (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    draft_id BIGINT NOT NULL,
    draft_version INT NOT NULL,
    actor_member_id BIGINT NOT NULL,
    command_id BIGINT NULL,
    selected_content_snapshot JSON NOT NULL,
    source_check_snapshot JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_ai_adoption_command (command_id),
    UNIQUE KEY uq_ai_adoption_scope (project_id, draft_id, id),
    CONSTRAINT fk_ai_adoption_draft FOREIGN KEY (project_id, draft_id) REFERENCES ai_draft (project_id, id),
    CONSTRAINT fk_ai_adoption_actor FOREIGN KEY (project_id, actor_member_id) REFERENCES project_member (project_id, id),
    CONSTRAINT fk_ai_adoption_command FOREIGN KEY (command_id) REFERENCES command_receipt (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_adoption_item (
    project_id BIGINT NOT NULL,
    draft_id BIGINT NOT NULL,
    adoption_id BIGINT NOT NULL,
    draft_item_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    PRIMARY KEY (draft_item_id),
    UNIQUE KEY uq_ai_adoption_task (task_id),
    CONSTRAINT fk_ai_adoption_item_adoption FOREIGN KEY (project_id, draft_id, adoption_id)
        REFERENCES ai_adoption (project_id, draft_id, id),
    CONSTRAINT fk_ai_adoption_item_draft_item FOREIGN KEY (project_id, draft_id, draft_item_id)
        REFERENCES ai_draft_item (project_id, draft_id, id),
    CONSTRAINT fk_ai_adoption_item_task FOREIGN KEY (project_id, task_id) REFERENCES task (project_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
