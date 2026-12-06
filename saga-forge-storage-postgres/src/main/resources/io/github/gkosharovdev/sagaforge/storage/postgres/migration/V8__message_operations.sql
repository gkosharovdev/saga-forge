-- Saga Forge PostgreSQL schema version 8 (specs/023-message-operations).
-- Applied by Flyway from classpath:io/github/gkosharovdev/sagaforge/storage/postgres/migration under Saga Forge's
-- own history table (saga_forge_schema_history by default); see docs/guide/schema.md. Released versions are
-- frozen: a schema change adds a new version.

-- The operator state of a stored message (specs/023-message-operations data-model.md "Storage: Postgres"): when it
-- was set aside, how the engine handled a given-up outbox command's failure report (it decides whether an operator
-- may redeliver it), and the latest operator action. NULL for existing rows.
ALTER TABLE saga_message_store ADD COLUMN IF NOT EXISTS set_aside_at TIMESTAMPTZ;
ALTER TABLE saga_message_store ADD COLUMN IF NOT EXISTS sender_reaction VARCHAR(16);
ALTER TABLE saga_message_store ADD COLUMN IF NOT EXISTS operator_action VARCHAR(16);
ALTER TABLE saga_message_store ADD COLUMN IF NOT EXISTS operator_name VARCHAR(200);
ALTER TABLE saga_message_store ADD COLUMN IF NOT EXISTS operator_reason VARCHAR(2000);
ALTER TABLE saga_message_store ADD COLUMN IF NOT EXISTS operator_at TIMESTAMPTZ;

ALTER TABLE saga_message_store DROP CONSTRAINT IF EXISTS sender_reaction_known;
ALTER TABLE saga_message_store ADD CONSTRAINT sender_reaction_known
    CHECK (sender_reaction IS NULL OR sender_reaction IN ('SENDER_REACTED', 'IGNORED', 'ANNOUNCED', 'UNKNOWN'));
ALTER TABLE saga_message_store DROP CONSTRAINT IF EXISTS operator_action_known;
ALTER TABLE saga_message_store ADD CONSTRAINT operator_action_known
    CHECK (operator_action IS NULL OR operator_action IN ('REDELIVERED', 'DISCARDED'));
ALTER TABLE saga_message_store DROP CONSTRAINT IF EXISTS operator_action_together;
ALTER TABLE saga_message_store ADD CONSTRAINT operator_action_together
    CHECK ((operator_action IS NULL) = (operator_name IS NULL)
       AND (operator_action IS NULL) = (operator_reason IS NULL)
       AND (operator_action IS NULL) = (operator_at IS NULL));
