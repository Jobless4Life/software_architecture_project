CREATE TABLE pending_hires (
    application_id CHAR(36) NOT NULL,
    requested_by_user_id CHAR(36) NOT NULL,
    note VARCHAR(1000) NULL,
    claimed_until DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (application_id),
    CONSTRAINT fk_pending_hires_application FOREIGN KEY (application_id) REFERENCES applications (id) ON DELETE CASCADE
);
