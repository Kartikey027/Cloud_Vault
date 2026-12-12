-- Durable background jobs (Phase 9): a queue in PostgreSQL, claimed with a lease and a fencing
-- token (ADR-011). Redis is not involved: the row is the only record of pending work.

CREATE TABLE background_jobs (
    id UUID PRIMARY KEY,
    type VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'READY',
    -- At most one unfinished job per key, so a periodic job cannot pile up while one is pending.
    dedupe_key VARCHAR(128),
    attempts INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 5,
    next_run_at TIMESTAMPTZ NOT NULL,
    -- Set while the job is RUNNING. lease_token changes with every claim, so a worker whose lease
    -- expired cannot finish a job that another worker has taken over.
    lease_token VARCHAR(64),
    lease_until TIMESTAMPTZ,
    heartbeat_at TIMESTAMPTZ,
    last_error VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    CONSTRAINT ck_background_jobs_type CHECK (type IN (
        'UPLOAD_CLEANUP', 'ORPHAN_RECONCILE', 'CHECKSUM_EXTRACT', 'QUOTA_REPAIR', 'TRASH_PURGE',
        'AUDIT_AGGREGATE')),
    CONSTRAINT ck_background_jobs_state
        CHECK (state IN ('READY', 'RUNNING', 'RETRY', 'DONE', 'FAILED')),
    CONSTRAINT ck_background_jobs_attempts CHECK (attempts >= 0 AND max_attempts >= 1),
    CONSTRAINT ck_background_jobs_lease CHECK (
        state <> 'RUNNING' OR (lease_token IS NOT NULL AND lease_until IS NOT NULL))
);

-- What a worker looks at: jobs that are due, oldest first.
CREATE INDEX idx_background_jobs_claim ON background_jobs (next_run_at, id)
    WHERE state IN ('READY', 'RETRY');

-- Expired leases, for the reaper and for taking a job over.
CREATE INDEX idx_background_jobs_lease ON background_jobs (lease_until)
    WHERE state = 'RUNNING';

CREATE UNIQUE INDEX uq_background_jobs_dedupe ON background_jobs (dedupe_key)
    WHERE dedupe_key IS NOT NULL AND state IN ('READY', 'RETRY', 'RUNNING');

-- What the server measured about a version: its SHA-256 and the content type its first bytes
-- point at. file_versions rows are immutable (ADR-010), so this lives beside them.
CREATE TABLE file_version_metadata (
    version_id UUID PRIMARY KEY REFERENCES file_versions (id) ON DELETE CASCADE,
    sha256 VARCHAR(64) NOT NULL,
    detected_content_type VARCHAR(255) NOT NULL,
    extracted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_file_version_metadata_sha256_hex CHECK (sha256 ~ '^[0-9a-f]{64}$')
);

-- One row per UTC day and audit action; recomputed, never incremented.
CREATE TABLE audit_daily_rollups (
    day DATE NOT NULL,
    action VARCHAR(64) NOT NULL,
    event_count BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (day, action),
    CONSTRAINT ck_audit_daily_rollups_count CHECK (event_count >= 0)
);
