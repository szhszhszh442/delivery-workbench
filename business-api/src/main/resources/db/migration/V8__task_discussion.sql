CREATE TABLE discussion_comment (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    parent_comment_id BIGINT NULL,
    author_member_id BIGINT NOT NULL,
    current_revision_id BIGINT NULL,
    version INT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_comment_scope (project_id, id),
    UNIQUE KEY uq_comment_task (project_id, task_id, id),
    CONSTRAINT fk_comment_task FOREIGN KEY (project_id, task_id) REFERENCES task (project_id, id),
    CONSTRAINT fk_comment_parent FOREIGN KEY (project_id, task_id, parent_comment_id)
        REFERENCES discussion_comment (project_id, task_id, id),
    CONSTRAINT fk_comment_author FOREIGN KEY (project_id, author_member_id) REFERENCES project_member (project_id, id),
    CONSTRAINT chk_comment_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE comment_revision (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    comment_id BIGINT NOT NULL,
    revision_no INT NOT NULL,
    content_markdown LONGTEXT NOT NULL,
    content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    editor_member_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_comment_revision_number (project_id, comment_id, revision_no),
    UNIQUE KEY uq_comment_revision_scope (project_id, comment_id, id),
    CONSTRAINT fk_comment_revision_comment FOREIGN KEY (project_id, comment_id) REFERENCES discussion_comment (project_id, id),
    CONSTRAINT fk_comment_revision_editor FOREIGN KEY (project_id, editor_member_id) REFERENCES project_member (project_id, id),
    CONSTRAINT chk_comment_revision_number CHECK (revision_no > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE discussion_comment ADD CONSTRAINT fk_comment_current_revision
    FOREIGN KEY (project_id, id, current_revision_id) REFERENCES comment_revision (project_id, comment_id, id);
