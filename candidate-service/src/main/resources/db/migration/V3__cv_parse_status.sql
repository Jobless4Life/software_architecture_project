-- Background CV parsing (ADR-011). Rows that existed before were parsed inside the upload request.
ALTER TABLE candidate_documents
    ADD COLUMN parse_status VARCHAR(16) NOT NULL DEFAULT 'PARSED',
    ADD COLUMN parsed_at DATETIME(6) NULL;
