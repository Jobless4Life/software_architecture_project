ALTER TABLE evaluations
    ADD CONSTRAINT uk_evaluation_application_interviewer UNIQUE (application_id, interviewer_user_id);
