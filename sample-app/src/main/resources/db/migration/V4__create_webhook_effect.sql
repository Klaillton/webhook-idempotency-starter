CREATE TABLE webhook_effect (
    source text NOT NULL,
    key text NOT NULL,
    CONSTRAINT webhook_effect_source_key_uq UNIQUE (source, key)
);
