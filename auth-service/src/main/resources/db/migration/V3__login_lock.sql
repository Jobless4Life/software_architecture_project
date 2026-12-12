ALTER TABLE users
    ADD COLUMN locked_until DATETIME(6) NULL;

CREATE TABLE login_attempts (
    id CHAR(36) NOT NULL,
    email VARCHAR(255) NOT NULL,
    attempted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id)
);
