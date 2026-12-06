-- Versions of an existing file, the recycle bin and retention (Phase 8).

-- A new version is uploaded through the ordinary upload pipeline; the session then targets a file
-- instead of a folder. No cascade: a session that targets a file must be dealt with before the file
-- is purged.
ALTER TABLE upload_sessions
    ADD COLUMN target_file_id UUID REFERENCES files (id);

ALTER TABLE upload_sessions
    ADD CONSTRAINT ck_upload_sessions_one_target
        CHECK (target_file_id IS NULL OR target_folder_id IS NULL);

CREATE INDEX idx_upload_sessions_target_file ON upload_sessions (target_file_id)
    WHERE target_file_id IS NOT NULL;

-- A version row is written once and never changed: restoring a version moves
-- files.current_version_id, it does not touch the version. The trigger makes that a database rule
-- rather than a convention, and reports it as an integrity violation so the application answers
-- 409 instead of 500.
CREATE FUNCTION file_versions_are_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'file_versions rows are immutable (id = %)', OLD.id
        USING ERRCODE = 'integrity_constraint_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_file_versions_immutable
    BEFORE UPDATE ON file_versions
    FOR EACH ROW EXECUTE FUNCTION file_versions_are_immutable();

-- The recycle bin: "what did I delete" and "what is ready to be purged" are the same range.
CREATE INDEX idx_folders_trash ON folders (owner_id, deleted_at DESC, id DESC)
    WHERE deleted_at IS NOT NULL;

CREATE INDEX idx_files_trash ON files (owner_id, deleted_at DESC, id DESC)
    WHERE deleted_at IS NOT NULL;
