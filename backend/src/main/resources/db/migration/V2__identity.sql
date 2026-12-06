-- Identity and audit (Phase 2).

CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    display_name VARCHAR(120),
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_users_email_not_blank CHECK (btrim(email) <> ''),
    CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETED'))
);

-- Uniqueness is enforced on the lower-cased address so that lookups and the
-- constraint always agree, regardless of the application's locale rules.
CREATE UNIQUE INDEX uq_users_email_lower ON users (lower(email));

CREATE TABLE quota_accounts (
    user_id UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    quota_bytes BIGINT NOT NULL,
    used_bytes BIGINT NOT NULL DEFAULT 0,
    reserved_bytes BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_quota_accounts_quota_positive CHECK (quota_bytes > 0),
    CONSTRAINT ck_quota_accounts_non_negative CHECK (used_bytes >= 0 AND reserved_bytes >= 0),
    CONSTRAINT ck_quota_accounts_within_limit CHECK (used_bytes + reserved_bytes <= quota_bytes)
);

-- One row per refresh token. Only the SHA-256 hash is stored. Rotating a token
-- revokes its row and points it at its replacement; family_id groups every
-- rotation of one sign-in so that reuse can revoke the whole chain.
CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL,
    family_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    replaced_by_id UUID REFERENCES auth_sessions (id) ON DELETE SET NULL,
    user_agent VARCHAR(512),
    ip_address VARCHAR(64),
    CONSTRAINT uq_auth_sessions_token_hash UNIQUE (token_hash),
    CONSTRAINT ck_auth_sessions_expiry CHECK (expires_at > created_at)
);

CREATE INDEX idx_auth_sessions_user ON auth_sessions (user_id);
CREATE INDEX idx_auth_sessions_family ON auth_sessions (family_id);
CREATE INDEX idx_auth_sessions_expires ON auth_sessions (expires_at);

-- Append-only activity log. actor_id is nullable and cleared on account
-- deletion so that history outlives the account.
CREATE TABLE audit_events (
    id UUID PRIMARY KEY,
    actor_id UUID REFERENCES users (id) ON DELETE SET NULL,
    action VARCHAR(64) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id UUID,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_audit_events_actor ON audit_events (actor_id, created_at DESC, id DESC);
