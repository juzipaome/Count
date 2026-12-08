ALTER TABLE business_transaction ADD COLUMN location_name TEXT;
-- statement
ALTER TABLE business_transaction ADD COLUMN location_address TEXT;
-- statement
ALTER TABLE business_transaction ADD COLUMN latitude REAL CHECK (latitude IS NULL OR (typeof(latitude) IN ('real','integer') AND latitude >= -90.0 AND latitude <= 90.0));
-- statement
ALTER TABLE business_transaction ADD COLUMN longitude REAL CHECK (longitude IS NULL OR (typeof(longitude) IN ('real','integer') AND longitude >= -180.0 AND longitude <= 180.0));
-- statement
CREATE TABLE transaction_tag (
    transaction_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
    tag_id INTEGER NOT NULL REFERENCES tag(id) ON DELETE RESTRICT,
    PRIMARY KEY (transaction_id, tag_id)
);
-- statement
CREATE INDEX ix_tag_transactions ON transaction_tag(tag_id, transaction_id);
-- statement
CREATE TABLE backup_metadata (
    id TEXT PRIMARY KEY NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('AUTO','MANUAL','PRE_RESTORE')),
    status TEXT NOT NULL CHECK (status IN ('STARTED','SUCCEEDED','FAILED')),
    format_version INTEGER NOT NULL CHECK (typeof(format_version) = 'integer' AND format_version >= 1),
    schema_version INTEGER NOT NULL CHECK (typeof(schema_version) = 'integer' AND schema_version >= 1),
    document_uri TEXT,
    sha256 TEXT,
    size_bytes INTEGER CHECK (size_bytes IS NULL OR (typeof(size_bytes) = 'integer' AND size_bytes >= 0)),
    started_at INTEGER NOT NULL CHECK (typeof(started_at) = 'integer'),
    finished_at INTEGER CHECK (finished_at IS NULL OR typeof(finished_at) = 'integer'),
    error_code TEXT
);
-- statement
CREATE INDEX ix_backup_retention ON backup_metadata(kind, status, finished_at);
-- statement
CREATE TRIGGER budget_plan_category_insert BEFORE INSERT ON budget_plan
WHEN NEW.category_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id AND direction='EXPENSE')
BEGIN SELECT RAISE(ABORT,'BUDGET_PLAN_CATEGORY_DIRECTION'); END;
-- statement
CREATE TRIGGER budget_plan_category_update BEFORE UPDATE OF category_id ON budget_plan
WHEN NEW.category_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id AND direction='EXPENSE')
BEGIN SELECT RAISE(ABORT,'BUDGET_PLAN_CATEGORY_DIRECTION'); END;
-- statement
CREATE TRIGGER budget_plan_category_direction_guard BEFORE UPDATE OF direction ON category
WHEN NEW.direction<>OLD.direction AND EXISTS(SELECT 1 FROM budget_plan WHERE category_id=OLD.id)
BEGIN SELECT RAISE(ABORT,'BUDGET_PLAN_CATEGORY_DIRECTION'); END;
