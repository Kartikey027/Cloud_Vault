-- Drive metadata (Phase 3): folders and files.
--
-- The drive root is virtual: folders.parent_id IS NULL and files.folder_id IS NULL mean
-- "the owner's root" (ADR-002). Ownership is enforced on every query; the foreign keys only
-- guarantee that an owner and a containing folder exist.

CREATE TABLE folders (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    parent_id UUID REFERENCES folders (id) ON DELETE CASCADE,
    name VARCHAR(255) NOT NULL,
    normalized_name VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CONSTRAINT ck_folders_name_not_blank CHECK (btrim(name) <> ''),
    CONSTRAINT ck_folders_normalized_name_not_blank CHECK (btrim(normalized_name) <> ''),
    CONSTRAINT ck_folders_not_own_parent CHECK (parent_id IS NULL OR parent_id <> id)
);

-- Case-insensitive uniqueness among live rows only, so a deleted name can be reused.
-- Two partial indexes are needed because NULL parent_id would defeat a single index.
CREATE UNIQUE INDEX uq_folders_root_name
    ON folders (owner_id, normalized_name)
    WHERE parent_id IS NULL AND deleted_at IS NULL;

CREATE UNIQUE INDEX uq_folders_parent_name
    ON folders (owner_id, parent_id, normalized_name)
    WHERE parent_id IS NOT NULL AND deleted_at IS NULL;

-- Keyset listing (folders before files, each ordered by name or creation time).
CREATE INDEX idx_folders_list_name
    ON folders (owner_id, parent_id, normalized_name COLLATE "C", id)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_folders_list_created
    ON folders (owner_id, parent_id, created_at, id)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_folders_search
    ON folders USING gin (normalized_name gin_trgm_ops)
    WHERE deleted_at IS NULL;

CREATE TABLE files (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    folder_id UUID REFERENCES folders (id) ON DELETE CASCADE,
    display_name VARCHAR(255) NOT NULL,
    normalized_name VARCHAR(255) NOT NULL,
    -- Plain UUID until file_versions exists (Phase 5); no foreign key yet by design.
    current_version_id UUID,
    state VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CONSTRAINT ck_files_name_not_blank CHECK (btrim(display_name) <> ''),
    CONSTRAINT ck_files_normalized_name_not_blank CHECK (btrim(normalized_name) <> ''),
    CONSTRAINT ck_files_state CHECK (state IN ('ACTIVE', 'UPLOADING'))
);

CREATE INDEX idx_files_list_name
    ON files (owner_id, folder_id, normalized_name COLLATE "C", id)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_files_list_created
    ON files (owner_id, folder_id, created_at, id)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_files_search
    ON files USING gin (normalized_name gin_trgm_ops)
    WHERE deleted_at IS NULL;
