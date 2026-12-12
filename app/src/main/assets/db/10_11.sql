DROP TRIGGER classification_rule_category_insert;
-- statement
DROP TRIGGER classification_rule_category_update;
-- statement
DROP TRIGGER classification_rule_category_direction_guard;
-- statement
CREATE TEMP TABLE v10_classification_rule AS
SELECT id, direction, source_platform, match_type, match_pattern, normalized_pattern,
       category_id, recommended_note, pending_note_candidate, pending_note_clear_count,
       origin, created_at, updated_at
FROM classification_rule;
-- statement
CREATE TEMP TABLE v10_rule_seq AS
SELECT name, seq FROM sqlite_sequence WHERE name='classification_rule';
-- statement
DROP TABLE classification_rule;
-- statement
CREATE TABLE classification_rule (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    direction TEXT NOT NULL CHECK (direction IN ('EXPENSE','INCOME')),
    source_platform TEXT CHECK (source_platform IS NULL OR (typeof(source_platform) = 'text' AND length(trim(source_platform)) > 0)),
    match_type TEXT NOT NULL CHECK (match_type IN ('EXACT','CONTAINS')),
    match_pattern TEXT NOT NULL CHECK (length(trim(match_pattern)) > 0),
    normalized_pattern TEXT NOT NULL CHECK (length(trim(normalized_pattern)) > 0),
    category_id INTEGER NOT NULL REFERENCES category(id) ON DELETE RESTRICT,
    recommended_note TEXT,
    pending_note_candidate TEXT,
    pending_note_clear_count INTEGER NOT NULL DEFAULT 0 CHECK (typeof(pending_note_clear_count) = 'integer' AND pending_note_clear_count >= 0),
    origin TEXT NOT NULL DEFAULT 'AUTO' CHECK (origin IN ('AUTO','MANUAL')),
    created_at INTEGER NOT NULL CHECK (typeof(created_at) = 'integer'),
    updated_at INTEGER NOT NULL CHECK (typeof(updated_at) = 'integer')
);
-- statement
INSERT INTO classification_rule(
    id, direction, source_platform, match_type, match_pattern, normalized_pattern,
    category_id, recommended_note, pending_note_candidate, pending_note_clear_count,
    origin, created_at, updated_at
)
SELECT
    id, direction, source_platform, match_type, match_pattern, normalized_pattern,
    category_id, recommended_note, pending_note_candidate, pending_note_clear_count,
    origin, created_at, updated_at
FROM v10_classification_rule;
-- statement
DROP TABLE v10_classification_rule;
-- statement
UPDATE sqlite_sequence
SET seq = MAX(seq, COALESCE((SELECT seq FROM v10_rule_seq WHERE name='classification_rule'), 0))
WHERE name='classification_rule';
-- statement
INSERT INTO sqlite_sequence(name, seq)
SELECT old.name, old.seq FROM v10_rule_seq old
WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence s WHERE s.name=old.name);
-- statement
DROP TABLE v10_rule_seq;
-- statement
CREATE INDEX ix_rule_category ON classification_rule(category_id);
-- statement
CREATE INDEX ix_rule_lookup ON classification_rule(direction, match_type, normalized_pattern);
-- statement
CREATE INDEX ix_rule_platform ON classification_rule(direction, source_platform, updated_at);
-- statement
CREATE TRIGGER classification_rule_category_insert BEFORE INSERT ON classification_rule
WHEN NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id AND direction=NEW.direction)
BEGIN SELECT RAISE(ABORT,'CLASSIFICATION_RULE_CATEGORY_DIRECTION'); END;
-- statement
CREATE TRIGGER classification_rule_category_update BEFORE UPDATE OF category_id, direction ON classification_rule
WHEN NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id AND direction=NEW.direction)
BEGIN SELECT RAISE(ABORT,'CLASSIFICATION_RULE_CATEGORY_DIRECTION'); END;
-- statement
CREATE TRIGGER classification_rule_category_direction_guard BEFORE UPDATE OF direction ON category
WHEN NEW.direction<>OLD.direction AND EXISTS(SELECT 1 FROM classification_rule WHERE category_id=OLD.id)
BEGIN SELECT RAISE(ABORT,'CLASSIFICATION_RULE_CATEGORY_DIRECTION'); END;
