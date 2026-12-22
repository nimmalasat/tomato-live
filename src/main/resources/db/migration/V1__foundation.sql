-- Proves that Flyway runs. Business tables arrive in Phase 2.
CREATE TABLE app_metadata (
    key   VARCHAR(100) PRIMARY KEY,
    value VARCHAR(255) NOT NULL
);

INSERT INTO app_metadata (key, value) VALUES ('schema_phase', 'foundation');
