-- Saga Forge PostgreSQL schema upgrade for specs/022-outbox-failure-policy (data-model.md "Storage: Postgres").
-- Applies to a database created from (or upgraded to) the schema.sql of specs/019 or later. Applied by the host
-- application when it does not let Flyway migrate; run it once, in one transaction, while no engine is running;
-- running it again changes nothing.

-- The cause chain of a recorded failure (specs/022-outbox-failure-policy data-model.md "Storage: Postgres"): the
-- exception types outermost first, whether the chain was cut, and the type that decided the classification.
-- NULL when the row has no failure; rows written before this version read as the cause type alone.
ALTER TABLE saga_instance ADD COLUMN IF NOT EXISTS failure_causes JSONB;
ALTER TABLE saga_lifecycle_history ADD COLUMN IF NOT EXISTS failure_causes JSONB;
