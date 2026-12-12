-- Shares (Phase 7): a share with one user (by e-mail) or a link share.
--
-- Only the SHA-256 of a link token is stored, so a database leak does not hand out working
-- links (ADR-009). resource_id is polymorphic - a file or a folder - and therefore carries no
-- foreign key; a share whose resource is soft-deleted is treated as unusable by the application.

CREATE TABLE shares (
    id UUID PRIMARY KEY,
    resource_type VARCHAR(16) NOT NULL,
    resource_id UUID NOT NULL,
    creator_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    recipient_email VARCHAR(254),
    token_hash VARCHAR(64),
    permission VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    CONSTRAINT ck_shares_resource_type CHECK (resource_type IN ('FILE', 'FOLDER')),
    CONSTRAINT ck_shares_permission CHECK (permission IN ('VIEW', 'DOWNLOAD')),
    CONSTRAINT ck_shares_one_target CHECK ((recipient_email IS NOT NULL) <> (token_hash IS NOT NULL)),
    CONSTRAINT ck_shares_recipient_not_blank
        CHECK (recipient_email IS NULL OR btrim(recipient_email) <> ''),
    CONSTRAINT ck_shares_token_hash_hex CHECK (token_hash IS NULL OR token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_shares_expiry_after_creation CHECK (expires_at IS NULL OR expires_at > created_at)
);

-- One live share per resource and recipient. Revoked rows stay for the audit trail and do not
-- block a new share.
CREATE UNIQUE INDEX uq_shares_active_recipient
    ON shares (resource_type, resource_id, recipient_email)
    WHERE recipient_email IS NOT NULL AND revoked_at IS NULL;

CREATE UNIQUE INDEX uq_shares_token_hash ON shares (token_hash) WHERE token_hash IS NOT NULL;

-- Permission checks (resource and recipient), the "shared with me" listing and the share dialog.
CREATE INDEX idx_shares_resource ON shares (resource_type, resource_id);
CREATE INDEX idx_shares_recipient
    ON shares (recipient_email, created_at DESC, id DESC)
    WHERE recipient_email IS NOT NULL AND revoked_at IS NULL;
CREATE INDEX idx_shares_creator ON shares (creator_id, resource_type, resource_id);
