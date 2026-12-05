-- Saga Forge PostgreSQL schema version 7 (specs/022-outbox-failure-policy).
-- Applied by Flyway from classpath:io/github/gkosharovdev/sagaforge/storage/postgres/migration under Saga Forge's
-- own history table (saga_forge_schema_history by default); see docs/guide/schema.md. Released versions are
-- frozen: a schema change adds a new version.

-- The cause chain of a recorded failure (specs/022-outbox-failure-policy data-model.md "Storage: Postgres"): the
-- exception types outermost first, whether the chain was cut, and the type that decided the classification.
-- NULL when the row has no failure; rows written before this version read as the cause type alone.
ALTER TABLE saga_instance ADD COLUMN IF NOT EXISTS failure_causes JSONB;
ALTER TABLE saga_lifecycle_history ADD COLUMN IF NOT EXISTS failure_causes JSONB;
