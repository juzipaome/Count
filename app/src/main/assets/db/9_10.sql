CREATE TABLE classification_rule (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    direction TEXT NOT NULL CHECK (direction IN ('EXPENSE','INCOME')),
    source_platform TEXT CHECK (source_platform IS NULL OR source_platform IN ('WECHAT','ALIPAY','MEITUAN','TAOBAO','DOUYIN','PINDUODUO')),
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
CREATE INDEX ix_rule_category ON classification_rule(category_id);
-- statement
CREATE INDEX ix_rule_lookup ON classification_rule(direction, match_type, normalized_pattern);
-- statement
CREATE INDEX ix_rule_platform ON classification_rule(direction, source_platform, updated_at);
-- statement
CREATE TABLE category_account_preference (
    category_id INTEGER PRIMARY KEY NOT NULL REFERENCES category(id) ON DELETE RESTRICT,
    account_id INTEGER NOT NULL REFERENCES account(id) ON DELETE RESTRICT,
    origin TEXT NOT NULL DEFAULT 'AUTO' CHECK (origin IN ('AUTO','MANUAL')),
    updated_at INTEGER NOT NULL CHECK (typeof(updated_at) = 'integer')
);
-- statement
CREATE INDEX ix_category_account_pref_account ON category_account_preference(account_id);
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
-- statement
CREATE TRIGGER category_account_pref_asset_insert BEFORE INSERT ON category_account_preference
WHEN NOT EXISTS(SELECT 1 FROM account WHERE id=NEW.account_id AND nature='ASSET')
BEGIN SELECT RAISE(ABORT,'CATEGORY_ACCOUNT_PREF_ASSET_ONLY'); END;
-- statement
CREATE TRIGGER category_account_pref_asset_update BEFORE UPDATE OF account_id ON category_account_preference
WHEN NOT EXISTS(SELECT 1 FROM account WHERE id=NEW.account_id AND nature='ASSET')
BEGIN SELECT RAISE(ABORT,'CATEGORY_ACCOUNT_PREF_ASSET_ONLY'); END;
