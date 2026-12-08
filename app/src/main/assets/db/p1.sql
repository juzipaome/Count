PRAGMA foreign_keys=ON;
CREATE TABLE currency_unit (
 code TEXT PRIMARY KEY NOT NULL CHECK(code GLOB '[A-Z][A-Z][A-Z]'),
 minor_unit INTEGER NOT NULL CHECK(typeof(minor_unit)='integer' AND minor_unit BETWEEN 0 AND 9)
);
CREATE TABLE account (
 id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
 name TEXT NOT NULL,
 account_type TEXT NOT NULL CHECK(account_type IN ('CASH','BANK','WALLET','PLATFORM','OTHER')),
 nature TEXT NOT NULL DEFAULT 'ASSET' CHECK(nature IN ('ASSET','LIABILITY')),
 currency_code TEXT NOT NULL REFERENCES currency_unit(code) ON DELETE RESTRICT,
 opening_minor INTEGER NOT NULL,
 opening_at INTEGER NOT NULL,
 icon_key TEXT,
 sort_order INTEGER NOT NULL DEFAULT 0,
 archived INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0,1)),
 credit_limit_minor INTEGER CHECK(credit_limit_minor IS NULL OR credit_limit_minor>=0),
 version INTEGER NOT NULL DEFAULT 1 CHECK(version>=1),
 CHECK(nature='ASSET'), CHECK(credit_limit_minor IS NULL),
 CHECK(typeof(opening_minor)='integer'),
 CHECK(credit_limit_minor IS NULL OR typeof(credit_limit_minor)='integer')
);
CREATE INDEX ix_account_currency ON account(currency_code);
CREATE TABLE category (
 id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
 parent_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
 direction TEXT NOT NULL CHECK(direction IN ('EXPENSE','INCOME')),
 name TEXT NOT NULL,
 icon_key TEXT,
 sort_order INTEGER NOT NULL DEFAULT 0,
 archived INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0,1)),
 CHECK(parent_id IS NULL OR parent_id<>id)
);
CREATE INDEX ix_category_parent ON category(parent_id,sort_order);

CREATE TRIGGER category_insert_guard BEFORE INSERT ON category BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category p WHERE p.id=NEW.parent_id
  AND (p.parent_id IS NOT NULL OR p.direction<>NEW.direction))
 THEN RAISE(ABORT,'CATEGORY_PARENT_MUST_BE_SAME_DIRECTION_ROOT') END;
END;
CREATE TRIGGER category_update_guard BEFORE UPDATE ON category BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category p WHERE p.id=NEW.parent_id
  AND (p.parent_id IS NOT NULL OR p.direction<>NEW.direction))
 THEN RAISE(ABORT,'CATEGORY_PARENT_MUST_BE_SAME_DIRECTION_ROOT') END;
 SELECT CASE WHEN NEW.parent_id IS NOT NULL AND EXISTS(SELECT 1 FROM category c WHERE c.parent_id=OLD.id)
 THEN RAISE(ABORT,'CATEGORY_MAX_TWO_LEVELS') END;
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category c WHERE c.parent_id=OLD.id AND c.direction<>NEW.direction)
 THEN RAISE(ABORT,'CATEGORY_CHILD_DIRECTION_MISMATCH') END;
END;
CREATE TRIGGER currency_unit_immutable BEFORE UPDATE ON currency_unit
WHEN (NEW.code<>OLD.code OR NEW.minor_unit<>OLD.minor_unit)
 AND EXISTS(SELECT 1 FROM account WHERE currency_code=OLD.code)
BEGIN SELECT RAISE(ABORT,'REFERENCED_CURRENCY_IS_IMMUTABLE'); END;
CREATE TABLE app_settings (
 id INTEGER PRIMARY KEY NOT NULL CHECK(id=1),
 format_version INTEGER NOT NULL DEFAULT 1,
 settings_json TEXT NOT NULL,
 updated_at INTEGER NOT NULL
);
PRAGMA user_version=1;
