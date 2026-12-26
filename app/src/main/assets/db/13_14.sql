CREATE TABLE recurring_rule (
    id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    effective_day INTEGER NOT NULL,
    start_day INTEGER NOT NULL,
    weekly INTEGER NOT NULL CHECK (weekly IN (0, 1)),
    scheduled_day INTEGER NOT NULL CHECK (scheduled_day BETWEEN 1 AND CASE weekly WHEN 1 THEN 7 ELSE 31 END),
    direction TEXT NOT NULL CHECK (direction IN ('EXPENSE', 'INCOME')),
    amount_minor INTEGER NOT NULL CHECK (typeof(amount_minor) = 'integer' AND amount_minor > 0),
    account_id INTEGER NOT NULL REFERENCES account(id) ON DELETE RESTRICT,
    category_id INTEGER NOT NULL REFERENCES category(id) ON DELETE RESTRICT,
    note TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'STOPPED')),
    PRIMARY KEY (id, revision)
);
-- statement
CREATE INDEX index_recurring_rule_account_id ON recurring_rule(account_id);
-- statement
CREATE INDEX index_recurring_rule_category_id ON recurring_rule(category_id);
