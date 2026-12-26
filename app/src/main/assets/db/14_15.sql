ALTER TABLE recurring_rule ADD COLUMN auto_post INTEGER NOT NULL DEFAULT 0 CHECK(auto_post IN (0,1));
-- statement
ALTER TABLE recurring_rule ADD COLUMN account_version INTEGER;
-- statement
ALTER TABLE recurring_rule ADD COLUMN category_name TEXT;
-- statement
ALTER TABLE recurring_rule ADD COLUMN category_parent_id INTEGER;
-- statement
ALTER TABLE recurring_rule ADD COLUMN next_day INTEGER;
-- statement
CREATE TABLE recurring_occurrence (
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
