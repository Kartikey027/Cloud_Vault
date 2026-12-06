-- CloudVault baseline.
--
-- gen_random_uuid() is built into PostgreSQL 13+ and needs no extension.
-- pg_trgm powers the case-insensitive substring search over drive metadata
-- (GIN trigram indexes are created with the drive tables in V3).

CREATE EXTENSION IF NOT EXISTS pg_trgm;
