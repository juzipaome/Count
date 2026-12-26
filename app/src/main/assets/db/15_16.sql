CREATE TEMP TABLE saved_occurrences AS SELECT * FROM recurring_occurrence;
-- statement
DROP TABLE recurring_occurrence;
-- statement
CREATE TEMP TABLE saved_rules AS SELECT * FROM recurring_rule;
-- statement
DROP TABLE recurring_rule;
-- statement
CREATE TABLE recurring_rule (
    id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    effective_day INTEGER NOT NULL,
    start_day INTEGER NOT NULL,
    weekly INTEGER NOT NULL CHECK (weekly IN (0, 1)),
    scheduled_day INTEGER NOT NULL CHECK (scheduled_day BETWEEN 1 AND CASE weekly WHEN 1 THEN 7 ELSE 31 END),
    direction TEXT NOT NULL CHECK (direction IN ('EXPENSE', 'INCOME', 'TRANSFER')),
    amount_minor INTEGER NOT NULL CHECK (typeof(amount_minor) = 'integer' AND amount_minor > 0),
    account_id INTEGER NOT NULL REFERENCES account(id) ON DELETE RESTRICT,
    category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    note TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'STOPPED')),
    auto_post INTEGER NOT NULL DEFAULT 0 CHECK(auto_post IN (0,1)),
    account_version INTEGER,
    category_name TEXT,
    category_parent_id INTEGER,
    next_day INTEGER,
    to_account_id INTEGER REFERENCES account(id) ON DELETE RESTRICT,
    to_account_version INTEGER,
    CHECK ((direction='TRANSFER' AND category_id IS NULL AND to_account_id IS NOT NULL AND account_id<>to_account_id)
        OR (direction<>'TRANSFER' AND category_id IS NOT NULL AND to_account_id IS NULL)),
    PRIMARY KEY (id, revision)
);
-- statement
CREATE INDEX index_recurring_rule_account_id ON recurring_rule(account_id);
-- statement
CREATE INDEX index_recurring_rule_category_id ON recurring_rule(category_id);
-- statement
CREATE INDEX index_recurring_rule_to_account_id ON recurring_rule(to_account_id);
-- statement
INSERT INTO recurring_rule SELECT *, NULL, NULL FROM saved_rules;
-- statement
DROP TABLE saved_rules;
-- statement
CREATE TABLE recurring_occurrence(
    rule_id TEXT NOT NULL,
    revision INTEGER NOT NULL,
    planned_day INTEGER NOT NULL CHECK(typeof(planned_day)='integer'),
    period TEXT NOT NULL,
    state TEXT NOT NULL CHECK(state IN ('DRAFT','REVIEW','MISSED','POSTED','SKIPPED')),
    reason TEXT,
    transaction_id INTEGER,
    PRIMARY KEY(rule_id, planned_day),
    FOREIGN KEY(rule_id, revision) REFERENCES recurring_rule(id, revision) ON DELETE RESTRICT,
    CHECK((state='POSTED') = (transaction_id IS NOT NULL))
);
-- statement
CREATE UNIQUE INDEX index_recurring_occurrence_rule_id_period ON recurring_occurrence(rule_id, period);
-- statement
CREATE INDEX index_recurring_occurrence_rule_id_revision ON recurring_occurrence(rule_id, revision);
-- statement
INSERT INTO recurring_occurrence SELECT * FROM saved_occurrences;
-- statement
DROP TABLE saved_occurrences;
