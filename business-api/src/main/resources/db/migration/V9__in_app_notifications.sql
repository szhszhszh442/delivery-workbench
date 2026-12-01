ALTER TABLE notification_delivery ADD KEY idx_delivery_lease (status, lease_until, id);

CREATE TABLE notification (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    event_id BIGINT NOT NULL,
    recipient_member_id BIGINT NOT NULL,
    kind VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    read_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_notification_recipient_event (event_id, recipient_member_id, kind),
    KEY idx_notification_recipient_read (recipient_member_id, read_at, id),
    CONSTRAINT fk_notification_event FOREIGN KEY (project_id, event_id) REFERENCES activity_event (project_id, id),
    CONSTRAINT fk_notification_recipient FOREIGN KEY (project_id, recipient_member_id) REFERENCES project_member (project_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
