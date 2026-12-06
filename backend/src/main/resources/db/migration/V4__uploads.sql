-- Upload sessions, their parts, and immutable file versions (Phase 5).

CREATE TABLE file_versions (
    id UUID PRIMARY KEY,
    file_id UUID NOT NULL REFERENCES files (id) ON DELETE CASCADE,
    version_number INTEGER NOT NULL,
    -- Random and opaque; a user file name never appears in a storage key.
    object_key VARCHAR(512) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 VARCHAR(64),
    content_type VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_file_versions_object_key UNIQUE (object_key),
    CONSTRAINT uq_file_versions_file_number UNIQUE (file_id, version_number),
    CONSTRAINT ck_file_versions_number_positive CHECK (version_number > 0),
    CONSTRAINT ck_file_versions_size_non_negative CHECK (size_bytes >= 0)
);

-- The placeholder column from V3 now points at a real version row.
ALTER TABLE files
    ADD CONSTRAINT fk_files_current_version
        FOREIGN KEY (current_version_id) REFERENCES file_versions (id);

CREATE TABLE upload_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    -- No cascade: a folder cannot be purged while an upload targets it.
    target_folder_id UUID REFERENCES folders (id),
    intended_name VARCHAR(255) NOT NULL,
    normalized_name VARCHAR(255) NOT NULL,
    total_size BIGINT NOT NULL,
    chunk_size INTEGER NOT NULL,
    part_count INTEGER NOT NULL,
    expected_checksum VARCHAR(64),
    content_type VARCHAR(255) NOT NULL,
    state VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    object_key VARCHAR(512) NOT NULL,
    -- Multipart upload id held by the object store; cleared once it is assembled.
    storage_upload_id VARCHAR(512),
    reservation_bytes BIGINT NOT NULL,
    file_id UUID REFERENCES files (id),
    error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_upload_sessions_object_key UNIQUE (object_key),
    CONSTRAINT ck_upload_sessions_total_size CHECK (total_size > 0),
    CONSTRAINT ck_upload_sessions_chunk_size CHECK (chunk_size > 0),
    CONSTRAINT ck_upload_sessions_part_count CHECK (part_count > 0 AND part_count <= 10000),
    CONSTRAINT ck_upload_sessions_reservation CHECK (reservation_bytes >= 0),
    CONSTRAINT ck_upload_sessions_state CHECK (
        state IN ('ACTIVE', 'FINALIZING', 'COMPLETED', 'ABORTED', 'EXPIRED', 'FAILED')),
    CONSTRAINT ck_upload_sessions_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_upload_sessions_completed_file CHECK (state <> 'COMPLETED' OR file_id IS NOT NULL)
);

CREATE INDEX idx_upload_sessions_user_state ON upload_sessions (user_id, state);
CREATE INDEX idx_upload_sessions_expires ON upload_sessions (expires_at) WHERE state = 'ACTIVE';

-- One row per part the application itself streamed. Parts uploaded straight to the object
-- store through a presigned URL are known to the store, not to this table.
CREATE TABLE upload_parts (
    upload_session_id UUID NOT NULL REFERENCES upload_sessions (id) ON DELETE CASCADE,
    part_number INTEGER NOT NULL,
    size_bytes BIGINT NOT NULL,
    checksum VARCHAR(64),
    etag VARCHAR(128),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (upload_session_id, part_number),
    CONSTRAINT ck_upload_parts_number_positive CHECK (part_number > 0),
    CONSTRAINT ck_upload_parts_size_positive CHECK (size_bytes > 0)
);
