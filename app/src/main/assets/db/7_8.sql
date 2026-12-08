CREATE TABLE recognition_task (
    id TEXT PRIMARY KEY NOT NULL,
    source_package TEXT NOT NULL,
    page_type TEXT NOT NULL CHECK (page_type IN ('PAYMENT_SUCCESS','HISTORY_DETAIL')),
    state TEXT NOT NULL CHECK (state IN (
        'CAPTURED','PROCESSING','NEEDS_REVIEW','RETRY_WAIT',
        'SAVED','FAILED','DISMISSED','DELETED'
    )),
    capture_at INTEGER NOT NULL CHECK (typeof(capture_at) = 'integer'),
    extracted_text TEXT,
    parsed_json TEXT,
    saved_transaction_id INTEGER REFERENCES business_transaction(id) ON DELETE SET NULL,
    base_transaction_version INTEGER CHECK (base_transaction_version IS NULL OR (typeof(base_transaction_version) = 'integer' AND base_transaction_version >= 1)),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (typeof(attempt_count) = 'integer' AND attempt_count >= 0),
    next_retry_at INTEGER CHECK (next_retry_at IS NULL OR typeof(next_retry_at) = 'integer'),
    run_token TEXT,
    last_error_code TEXT,
    version INTEGER NOT NULL DEFAULT 1 CHECK (typeof(version) = 'integer' AND version >= 1),
    created_at INTEGER NOT NULL CHECK (typeof(created_at) = 'integer'),
    updated_at INTEGER NOT NULL CHECK (typeof(updated_at) = 'integer')
);
-- statement
CREATE TABLE recognition_identity (
    namespace TEXT NOT NULL,
    identity_kind TEXT NOT NULL,
    identity_value TEXT NOT NULL,
    task_id TEXT NOT NULL REFERENCES recognition_task(id) ON DELETE RESTRICT,
    transaction_id INTEGER REFERENCES business_transaction(id) ON DELETE SET NULL,
    PRIMARY KEY (namespace, identity_kind, identity_value)
);
-- statement
CREATE INDEX ix_task_queue ON recognition_task(state, next_retry_at);
-- statement
CREATE INDEX ix_task_saved ON recognition_task(saved_transaction_id);
-- statement
CREATE INDEX ix_identity_task ON recognition_identity(task_id);
-- statement
CREATE INDEX ix_identity_transaction ON recognition_identity(transaction_id);
