CREATE TABLE tag (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    name TEXT NOT NULL UNIQUE,
    archived INTEGER NOT NULL DEFAULT 0 CHECK (archived IN (0,1))
);
-- statement
CREATE TABLE budget_plan (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    name TEXT NOT NULL,
    currency_code TEXT NOT NULL REFERENCES currency_unit(code) ON DELETE RESTRICT,
    scope_type TEXT NOT NULL CHECK (scope_type IN ('TOTAL','CATEGORY','TAG')),
    category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    tag_id INTEGER REFERENCES tag(id) ON DELETE RESTRICT,
    cycle TEXT NOT NULL CHECK (cycle IN ('MONTH','CUSTOM')),
    rollover_policy TEXT NOT NULL DEFAULT 'NONE',
    archived INTEGER NOT NULL DEFAULT 0 CHECK (archived IN (0,1)),
    CHECK ((scope_type = 'TOTAL' AND category_id IS NULL AND tag_id IS NULL)
        OR (scope_type = 'CATEGORY' AND category_id IS NOT NULL AND tag_id IS NULL)
        OR (scope_type = 'TAG' AND category_id IS NULL AND tag_id IS NOT NULL))
);
-- statement
CREATE TABLE budget_period (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    plan_id INTEGER NOT NULL REFERENCES budget_plan(id) ON DELETE RESTRICT,
    start_date TEXT NOT NULL,
    end_date TEXT NOT NULL,
    limit_minor INTEGER NOT NULL CHECK (limit_minor >= 0),
    UNIQUE (plan_id, start_date),
    CHECK (start_date < end_date),
    CHECK (typeof(limit_minor) = 'integer')
);
-- statement
CREATE INDEX ix_budget_currency ON budget_plan(currency_code);
-- statement
CREATE INDEX ix_budget_category ON budget_plan(category_id);
-- statement
CREATE INDEX ix_budget_tag ON budget_plan(tag_id);
-- statement
DROP INDEX IF EXISTS ix_settlement_expense;
