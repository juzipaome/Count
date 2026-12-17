CREATE TABLE recognition_candidate_index (
    task_id TEXT PRIMARY KEY NOT NULL REFERENCES recognition_task(id) ON DELETE CASCADE,
    namespace TEXT NOT NULL,
    tx_type TEXT NOT NULL,
    observed_amount_minor INTEGER CHECK (observed_amount_minor IS NULL OR typeof(observed_amount_minor) = 'integer'),
    observed_original_minor INTEGER CHECK (observed_original_minor IS NULL OR typeof(observed_original_minor) = 'integer'),
    observed_time_ms INTEGER CHECK (observed_time_ms IS NULL OR typeof(observed_time_ms) = 'integer'),
    time_has_seconds INTEGER NOT NULL DEFAULT 0 CHECK (typeof(time_has_seconds) = 'integer' AND time_has_seconds IN (0, 1)),
    capture_at INTEGER NOT NULL CHECK (typeof(capture_at) = 'integer'),
    normalized_merchant TEXT,
    synthetic_key TEXT
);
-- statement
CREATE INDEX ix_rec_cand_time_amount ON recognition_candidate_index(namespace, tx_type, observed_amount_minor, observed_time_ms);
-- statement
CREATE INDEX ix_rec_cand_orig_amount ON recognition_candidate_index(namespace, tx_type, observed_original_minor, capture_at);
-- statement
CREATE INDEX ix_rec_cand_merchant_amount ON recognition_candidate_index(namespace, tx_type, normalized_merchant, observed_amount_minor);
-- statement
CREATE INDEX ix_rec_cand_capture ON recognition_candidate_index(tx_type, observed_amount_minor, capture_at);
-- statement
CREATE INDEX ix_rec_cand_ns_capture ON recognition_candidate_index(namespace, tx_type, capture_at);
-- statement
CREATE INDEX ix_rec_cand_synthetic ON recognition_candidate_index(namespace, synthetic_key);
-- statement
CREATE TABLE recognition_alias_index (
    namespace TEXT NOT NULL,
    alias_kind TEXT NOT NULL,
    alias_value TEXT NOT NULL,
    task_id TEXT NOT NULL REFERENCES recognition_task(id) ON DELETE CASCADE,
    PRIMARY KEY (namespace, alias_kind, alias_value, task_id)
);
-- statement
CREATE INDEX ix_rec_alias_lookup ON recognition_alias_index(namespace, alias_kind, alias_value);
-- statement
CREATE INDEX ix_rec_alias_task ON recognition_alias_index(task_id);
