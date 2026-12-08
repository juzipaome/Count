-- Room runs this rebuild in the migration transaction after the denomination preflight.
DROP TRIGGER category_insert_guard;
-- statement
DROP TRIGGER category_update_guard;
-- statement
DROP VIEW v_live_transaction;
-- statement
DROP VIEW v_live_account_entry;
-- statement
DROP TRIGGER referenced_account_currency;
-- statement
DROP TRIGGER referenced_account_opening;
-- statement
DROP TRIGGER currency_unit_immutable;
-- statement
DROP TRIGGER referenced_category_direction;
-- statement
DROP TRIGGER entry_insert_guard;
-- statement
DROP TRIGGER entry_update_guard;
-- statement
DROP TRIGGER transaction_financial_update;
-- statement
DROP TRIGGER transaction_category_insert;
-- statement
DROP TRIGGER transaction_category_update;
-- statement
DROP TRIGGER item_insert_guard;
-- statement
DROP TRIGGER item_update_guard;
-- statement
DROP VIEW v_effective_allocation;
-- statement
DROP VIEW v_expense_components;
-- statement
DROP TRIGGER allocation_insert_guard;
-- statement
DROP TRIGGER allocation_update_guard;
-- statement
DROP TRIGGER allocation_transaction_guard;
-- statement
DROP TRIGGER receipt_income_insert_guard;
-- statement
DROP TRIGGER receipt_income_update_guard;
-- statement
DROP TRIGGER receipt_income_category_guard;
-- statement
DROP TRIGGER receipt_income_transaction_guard;
-- statement
DROP TRIGGER receipt_income_allocation_insert;
-- statement
DROP TRIGGER receipt_income_allocation_update;
-- statement
CREATE TEMP TABLE v5_sequences AS SELECT * FROM sqlite_sequence;
-- statement
CREATE TEMP TABLE v5_account AS SELECT id, name, account_type, nature, opening_minor, opening_at, icon_key, sort_order, archived, credit_limit_minor, version FROM account;
-- statement
CREATE TEMP TABLE v5_business_transaction AS SELECT id, operation_key, type, settlement_minor, occurred_at, utc_offset_min, time_precision, category_id, merchant, note, discount_minor, fee_minor, fee_parent_id, debt_case_id, source, created_at, updated_at, is_deleted, deleted_at, version FROM business_transaction;
-- statement
CREATE TEMP TABLE v5_account_entry AS SELECT id, transaction_id, account_id, role, delta_minor, reconciled, reconciled_at FROM account_entry;
-- statement
CREATE TEMP TABLE v5_transaction_item AS SELECT id, transaction_id, line_no, product_name, quantity_text, observed_settlement_minor, suggested_category_id, category_id, source, note FROM transaction_item;
-- statement
CREATE TEMP TABLE v5_settlement_case AS SELECT expense_id, kind, status, expected_receipt_minor, closed_at, note, version, auto_closed FROM settlement_case;
-- statement
CREATE TEMP TABLE v5_consumption_allocation AS SELECT receipt_id, expense_id, amount_minor, link_state FROM consumption_allocation;
-- statement
CREATE TEMP TABLE v5_budget_plan AS SELECT id, name, scope_type, category_id, tag_id, cycle, rollover_policy, archived FROM budget_plan;
-- statement
CREATE TEMP TABLE v5_budget_period AS SELECT id, plan_id, start_date, end_date, limit_minor FROM budget_period;
-- statement
CREATE TEMP TABLE v5_receipt_income AS SELECT receipt_id, category_id, amount_minor FROM receipt_income;
-- statement
CREATE TEMP TABLE v5_original_amounts AS
SELECT t.id AS transaction_id, NULL AS item_id, t.original_minor AS amount_minor,
       t.original_currency AS code, u.minor_unit AS fraction_digits
FROM business_transaction t LEFT JOIN currency_unit u ON u.code=t.original_currency
WHERE t.original_minor IS NOT NULL OR t.original_currency IS NOT NULL
UNION ALL
SELECT t.id, i.id, i.observed_original_minor, t.original_currency, u.minor_unit
FROM transaction_item i JOIN business_transaction t ON t.id=i.transaction_id
LEFT JOIN currency_unit u ON u.code=t.original_currency
WHERE i.observed_original_minor IS NOT NULL;
-- statement
DROP TABLE receipt_income;
-- statement
DROP TABLE budget_period;
-- statement
DROP TABLE budget_plan;
-- statement
DROP TABLE consumption_allocation;
-- statement
DROP TABLE settlement_case;
-- statement
DROP TABLE transaction_item;
-- statement
DROP TABLE account_entry;
-- statement
DROP TABLE business_transaction;
-- statement
DROP TABLE account;
-- statement
DROP TABLE currency_unit;
-- statement
CREATE TABLE account (
 id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
 name TEXT NOT NULL,
 account_type TEXT NOT NULL CHECK(account_type IN ('CASH','BANK','WALLET','PLATFORM','OTHER')),
 nature TEXT NOT NULL DEFAULT 'ASSET' CHECK(nature IN ('ASSET','LIABILITY')),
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
-- statement
INSERT INTO account SELECT * FROM v5_account;
-- statement
DROP TABLE v5_account;
-- statement
CREATE TABLE business_transaction (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    operation_key TEXT NOT NULL,
    type TEXT NOT NULL CHECK (type IN (
        'EXPENSE','INCOME','TRANSFER','ADJUSTMENT',
        'REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT',
        'LOAN_LEND','LOAN_COLLECT','LOAN_BORROW','LOAN_REPAY'
    )),
    settlement_minor INTEGER NOT NULL,
    occurred_at INTEGER NOT NULL,
    utc_offset_min INTEGER NOT NULL CHECK (utc_offset_min BETWEEN -840 AND 840),
    time_precision TEXT NOT NULL DEFAULT 'EXACT'
                   CHECK (time_precision IN ('EXACT','MINUTE','DAY')),
    category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    merchant TEXT,
    note TEXT,
    discount_minor INTEGER NOT NULL DEFAULT 0 CHECK (discount_minor >= 0),
    fee_minor INTEGER NOT NULL DEFAULT 0 CHECK (fee_minor >= 0),
    fee_parent_id INTEGER REFERENCES business_transaction(id) ON DELETE SET NULL,
    debt_case_id INTEGER REFERENCES debt_case(id) ON DELETE RESTRICT,
    source TEXT NOT NULL CHECK (source IN ('MANUAL','AUTOMATION','IMPORT')),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    is_deleted INTEGER NOT NULL DEFAULT 0 CHECK (is_deleted IN (0,1)),
    deleted_at INTEGER,
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    CHECK ((is_deleted = 0 AND deleted_at IS NULL)
        OR (is_deleted = 1 AND deleted_at IS NOT NULL AND typeof(deleted_at) = 'integer')),
    CHECK ((type = 'ADJUSTMENT' AND settlement_minor <> 0)
        OR (type <> 'ADJUSTMENT' AND settlement_minor > 0)),
    CHECK (fee_parent_id IS NULL OR fee_parent_id <> id),
    CHECK (typeof(settlement_minor) = 'integer'),
    CHECK (typeof(discount_minor) = 'integer' AND typeof(fee_minor) = 'integer')
);
-- statement
INSERT INTO business_transaction SELECT * FROM v5_business_transaction;
-- statement
DROP TABLE v5_business_transaction;
-- statement
CREATE TABLE account_entry (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    transaction_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
    account_id INTEGER NOT NULL REFERENCES account(id) ON DELETE RESTRICT,
    role TEXT NOT NULL CHECK (role IN ('SINGLE','TRANSFER_OUT','TRANSFER_IN')),
    delta_minor INTEGER NOT NULL CHECK (delta_minor <> 0),
    reconciled INTEGER NOT NULL DEFAULT 0 CHECK (reconciled IN (0,1)),
    reconciled_at INTEGER,
    CHECK ((reconciled = 0 AND reconciled_at IS NULL)
        OR (reconciled = 1 AND reconciled_at IS NOT NULL)),
    CHECK (typeof(delta_minor) = 'integer')
);
-- statement
INSERT INTO account_entry SELECT * FROM v5_account_entry;
-- statement
DROP TABLE v5_account_entry;
-- statement
CREATE TABLE transaction_item (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    transaction_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
    line_no INTEGER NOT NULL CHECK (line_no >= 1),
    product_name TEXT NOT NULL CHECK (length(trim(product_name)) > 0),
    quantity_text TEXT,
    observed_settlement_minor INTEGER
        CHECK (observed_settlement_minor IS NULL OR observed_settlement_minor >= 0),
    suggested_category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    source TEXT NOT NULL CHECK (source IN ('MANUAL','RULE','AI','IMPORT')),
    note TEXT,
    CHECK (observed_settlement_minor IS NULL OR typeof(observed_settlement_minor) = 'integer')
);
-- statement
INSERT INTO transaction_item SELECT * FROM v5_transaction_item;
-- statement
DROP TABLE v5_transaction_item;
-- statement
CREATE TABLE settlement_case (
 expense_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
 kind TEXT NOT NULL CHECK(kind IN ('REIMBURSEMENT','AA')),
 status TEXT NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','CLOSED')),
 expected_receipt_minor INTEGER CHECK(expected_receipt_minor IS NULL OR (expected_receipt_minor>=0 AND typeof(expected_receipt_minor)='integer')),
 closed_at INTEGER,
 note TEXT,
 version INTEGER NOT NULL DEFAULT 1 CHECK(version>=1), auto_closed INTEGER NOT NULL DEFAULT 0 CHECK(auto_closed IN (0,1)),
 PRIMARY KEY(expense_id,kind),
 CHECK((status='OPEN' AND closed_at IS NULL) OR (status='CLOSED' AND closed_at IS NOT NULL))
);
-- statement
INSERT INTO settlement_case SELECT * FROM v5_settlement_case;
-- statement
DROP TABLE v5_settlement_case;
-- statement
CREATE TABLE consumption_allocation (
 receipt_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
 expense_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
 amount_minor INTEGER NOT NULL CHECK(amount_minor>0 AND typeof(amount_minor)='integer'),
 link_state TEXT NOT NULL DEFAULT 'ACTIVE' CHECK(link_state IN ('ACTIVE','SUSPENDED','CONFLICT')),
 PRIMARY KEY(receipt_id,expense_id),
 CHECK(receipt_id<>expense_id)
);
-- statement
INSERT INTO consumption_allocation SELECT * FROM v5_consumption_allocation;
-- statement
DROP TABLE v5_consumption_allocation;
-- statement
CREATE TABLE budget_plan (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    name TEXT NOT NULL,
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
INSERT INTO budget_plan SELECT * FROM v5_budget_plan;
-- statement
DROP TABLE v5_budget_plan;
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
INSERT INTO budget_period SELECT * FROM v5_budget_period;
-- statement
DROP TABLE v5_budget_period;
-- statement
CREATE TABLE receipt_income (
 receipt_id INTEGER NOT NULL PRIMARY KEY REFERENCES business_transaction(id) ON DELETE CASCADE,
 category_id INTEGER NOT NULL REFERENCES category(id) ON DELETE RESTRICT,
 amount_minor INTEGER NOT NULL CHECK(typeof(amount_minor)='integer' AND amount_minor>0)
);
-- statement
INSERT INTO receipt_income SELECT * FROM v5_receipt_income;
-- statement
DROP TABLE v5_receipt_income;
-- statement
CREATE TABLE legacy_original_amount (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    transaction_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
    item_id INTEGER,
    amount_minor INTEGER NOT NULL CHECK(typeof(amount_minor)='integer' AND amount_minor>=0),
    code TEXT NOT NULL CHECK(code GLOB '[A-Z][A-Z][A-Z]'),
    fraction_digits INTEGER NOT NULL CHECK(typeof(fraction_digits)='integer' AND fraction_digits BETWEEN 0 AND 9)
);
-- statement
INSERT INTO legacy_original_amount (transaction_id, item_id, amount_minor, code, fraction_digits)
SELECT transaction_id, item_id, amount_minor, code, fraction_digits FROM v5_original_amounts;
-- statement
DROP TABLE v5_original_amounts;
-- statement
CREATE INDEX ix_legacy_original_transaction ON legacy_original_amount(transaction_id);
-- statement
UPDATE sqlite_sequence SET seq=MAX(seq, (SELECT old.seq FROM v5_sequences old WHERE old.name=sqlite_sequence.name))
WHERE name IN (SELECT name FROM v5_sequences);
-- statement
INSERT INTO sqlite_sequence(name,seq)
SELECT old.name, old.seq FROM v5_sequences old
WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence s WHERE s.name=old.name);
-- statement
DROP TABLE v5_sequences;
-- statement
CREATE TRIGGER category_insert_guard BEFORE INSERT ON category BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category p WHERE p.id=NEW.parent_id
  AND (p.parent_id IS NOT NULL OR p.direction<>NEW.direction))
 THEN RAISE(ABORT,'CATEGORY_PARENT_MUST_BE_SAME_DIRECTION_ROOT') END;
END;
-- statement
CREATE TRIGGER category_update_guard BEFORE UPDATE ON category BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category p WHERE p.id=NEW.parent_id
  AND (p.parent_id IS NOT NULL OR p.direction<>NEW.direction))
 THEN RAISE(ABORT,'CATEGORY_PARENT_MUST_BE_SAME_DIRECTION_ROOT') END;
 SELECT CASE WHEN NEW.parent_id IS NOT NULL AND EXISTS(SELECT 1 FROM category c WHERE c.parent_id=OLD.id)
 THEN RAISE(ABORT,'CATEGORY_MAX_TWO_LEVELS') END;
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category c WHERE c.parent_id=OLD.id AND c.direction<>NEW.direction)
 THEN RAISE(ABORT,'CATEGORY_CHILD_DIRECTION_MISMATCH') END;
END;
-- statement
CREATE UNIQUE INDEX ux_tx_operation ON business_transaction(operation_key);
-- statement
CREATE INDEX ix_tx_time ON business_transaction(is_deleted,occurred_at,id);
-- statement
CREATE INDEX ix_tx_type_time ON business_transaction(is_deleted,type,occurred_at,id);
-- statement
CREATE INDEX ix_tx_category ON business_transaction(category_id);
-- statement
CREATE INDEX ix_tx_trash ON business_transaction(is_deleted,deleted_at,id);
-- statement
CREATE INDEX ix_tx_debt ON business_transaction(debt_case_id);
-- statement
CREATE INDEX ix_tx_fee_parent ON business_transaction(fee_parent_id);
-- statement
CREATE UNIQUE INDEX ux_entry_role ON account_entry(transaction_id,role);
-- statement
CREATE INDEX ix_entry_account ON account_entry(account_id);
-- statement
CREATE UNIQUE INDEX ux_item_line ON transaction_item(transaction_id,line_no);
-- statement
CREATE INDEX ix_item_category ON transaction_item(category_id);
-- statement
CREATE INDEX ix_item_suggested_category ON transaction_item(suggested_category_id);
-- statement
CREATE VIEW `v_live_transaction` AS SELECT * FROM business_transaction WHERE is_deleted = 0;
-- statement
CREATE VIEW `v_live_account_entry` AS SELECT e.id AS entry_id, e.transaction_id, e.account_id, e.role,
    e.delta_minor, typeof(e.delta_minor) AS delta_storage_type, e.reconciled, e.reconciled_at,
    t.occurred_at, t.type AS business_type
    FROM account_entry e JOIN v_live_transaction t ON t.id = e.transaction_id;
-- statement
CREATE TRIGGER referenced_account_opening BEFORE UPDATE OF opening_minor,opening_at ON account
WHEN (NEW.opening_minor<>OLD.opening_minor OR NEW.opening_at<>OLD.opening_at)
 AND EXISTS(SELECT 1 FROM account_entry WHERE account_id=OLD.id)
 AND NOT (NEW.opening_at<OLD.opening_at AND NEW.version=OLD.version+1 AND typeof(NEW.version)='integer')
BEGIN SELECT RAISE(ABORT,'ACCOUNT_OPENING_REQUIRES_CONFIRMED_MOVE'); END;
-- statement
CREATE TRIGGER referenced_category_direction BEFORE UPDATE OF direction ON category
WHEN NEW.direction<>OLD.direction AND (
 EXISTS(SELECT 1 FROM business_transaction WHERE category_id=OLD.id) OR
 EXISTS(SELECT 1 FROM transaction_item WHERE category_id=OLD.id OR suggested_category_id=OLD.id))
BEGIN SELECT RAISE(ABORT,'CATEGORY_DIRECTION_REFERENCED'); END;
-- statement
CREATE TRIGGER entry_insert_guard BEFORE INSERT ON account_entry BEGIN
 SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM account a JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE a.id=NEW.account_id AND a.nature='ASSET'
 AND ((t.type='TRANSFER' AND ((NEW.role='TRANSFER_OUT' AND NEW.delta_minor=-t.settlement_minor)
 OR (NEW.role='TRANSFER_IN' AND NEW.delta_minor=t.settlement_minor)))
 OR (NEW.role='SINGLE' AND ((t.type IN ('EXPENSE','LOAN_LEND','LOAN_REPAY') AND NEW.delta_minor=-t.settlement_minor)
 OR (t.type IN ('INCOME','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT','LOAN_COLLECT','LOAN_BORROW') AND NEW.delta_minor=t.settlement_minor)))))
 THEN RAISE(ABORT,'ENTRY_ROLE_OR_AMOUNT_MISMATCH') END;
END;
-- statement
CREATE TRIGGER entry_update_guard BEFORE UPDATE ON account_entry BEGIN
 SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM account a JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE a.id=NEW.account_id AND a.nature='ASSET'
 AND ((t.type='TRANSFER' AND ((NEW.role='TRANSFER_OUT' AND NEW.delta_minor=-t.settlement_minor)
 OR (NEW.role='TRANSFER_IN' AND NEW.delta_minor=t.settlement_minor)))
 OR (NEW.role='SINGLE' AND ((t.type IN ('EXPENSE','LOAN_LEND','LOAN_REPAY') AND NEW.delta_minor=-t.settlement_minor)
 OR (t.type IN ('INCOME','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT','LOAN_COLLECT','LOAN_BORROW') AND NEW.delta_minor=t.settlement_minor)))))
 THEN RAISE(ABORT,'ENTRY_ROLE_OR_AMOUNT_MISMATCH') END;
END;
-- statement
CREATE TRIGGER transaction_financial_update BEFORE UPDATE OF type,settlement_minor ON business_transaction
WHEN EXISTS(SELECT 1 FROM account_entry WHERE transaction_id=OLD.id)
BEGIN SELECT RAISE(ABORT,'UPDATE_FINANCIAL_FIELDS_REQUIRES_ENTRY_REPLACEMENT'); END;
-- statement
CREATE TRIGGER transaction_category_insert BEFORE INSERT ON business_transaction
WHEN NEW.category_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id
 AND direction=CASE WHEN NEW.type='INCOME' THEN 'INCOME' ELSE 'EXPENSE' END)
BEGIN SELECT RAISE(ABORT,'TRANSACTION_CATEGORY_DIRECTION'); END;
-- statement
CREATE TRIGGER transaction_category_update BEFORE UPDATE ON business_transaction
WHEN NEW.category_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id
 AND direction=CASE WHEN NEW.type='INCOME' THEN 'INCOME' ELSE 'EXPENSE' END)
BEGIN SELECT RAISE(ABORT,'TRANSACTION_CATEGORY_DIRECTION'); END;
-- statement
CREATE TRIGGER item_insert_guard BEFORE INSERT ON transaction_item BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category c JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE c.id IN (NEW.category_id,NEW.suggested_category_id) AND c.direction<>CASE WHEN t.type='INCOME' THEN 'INCOME' ELSE 'EXPENSE' END)
 THEN RAISE(ABORT,'ITEM_CATEGORY_DIRECTION') END;
END;
-- statement
CREATE TRIGGER item_update_guard BEFORE UPDATE ON transaction_item BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category c JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE c.id IN (NEW.category_id,NEW.suggested_category_id) AND c.direction<>CASE WHEN t.type='INCOME' THEN 'INCOME' ELSE 'EXPENSE' END)
 THEN RAISE(ABORT,'ITEM_CATEGORY_DIRECTION') END;
END;
-- statement
CREATE INDEX ix_allocation_expense ON consumption_allocation(expense_id,link_state,receipt_id);
-- statement
CREATE VIEW `v_effective_allocation` AS SELECT a.receipt_id, a.expense_id, a.amount_minor
    FROM consumption_allocation a JOIN v_live_transaction r ON r.id=a.receipt_id
    JOIN v_live_transaction e ON e.id=a.expense_id WHERE a.link_state='ACTIVE';
-- statement
CREATE VIEW `v_expense_components` AS WITH credit AS (
    SELECT a.expense_id,
      SUM(CASE WHEN r.type IN ('REFUND','REBATE') THEN a.amount_minor ELSE 0 END) AS refund_rebate_minor,
      SUM(CASE WHEN r.type='REIMBURSEMENT' THEN a.amount_minor ELSE 0 END) AS reimbursement_minor,
      SUM(CASE WHEN r.type='AA_RECEIPT' THEN a.amount_minor ELSE 0 END) AS aa_minor
    FROM v_effective_allocation a JOIN v_live_transaction r ON r.id=a.receipt_id GROUP BY a.expense_id
), settlement AS (
    SELECT sc.expense_id, SUM(CASE WHEN sc.status='OPEN' THEN 1 ELSE 0 END) AS open_count
    FROM settlement_case sc JOIN v_live_transaction e ON e.id=sc.expense_id GROUP BY sc.expense_id
), restoration_conflict AS (
    SELECT a.expense_id, COUNT(*) AS restore_conflict_count
    FROM consumption_allocation a JOIN v_live_transaction r ON r.id=a.receipt_id
    JOIN v_live_transaction e ON e.id=a.expense_id WHERE a.link_state='CONFLICT' GROUP BY a.expense_id
)
SELECT t.id AS expense_id, t.category_id,
    date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min)) AS expense_date,
    t.settlement_minor AS gross_minor,
    COALESCE(c.refund_rebate_minor,0) AS refund_rebate_minor,
    COALESCE(c.reimbursement_minor,0) AS reimbursement_minor,
    COALESCE(c.aa_minor,0) AS aa_minor,
    COALESCE(s.open_count,0) AS open_count,
    COALESCE(rc.restore_conflict_count,0) AS restore_conflict_count,
    typeof(t.settlement_minor) AS gross_storage_type,
    typeof(COALESCE(c.refund_rebate_minor,0)) AS refund_storage_type,
    typeof(COALESCE(c.reimbursement_minor,0)) AS reimbursement_storage_type,
    typeof(COALESCE(c.aa_minor,0)) AS aa_storage_type
FROM v_live_transaction t LEFT JOIN credit c ON c.expense_id=t.id
LEFT JOIN settlement s ON s.expense_id=t.id
LEFT JOIN restoration_conflict rc ON rc.expense_id=t.id WHERE t.type='EXPENSE';
-- statement
CREATE TRIGGER allocation_insert_guard BEFORE INSERT ON consumption_allocation BEGIN
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND NOT EXISTS(SELECT 1 FROM business_transaction r JOIN business_transaction e
  ON e.id=NEW.expense_id WHERE r.id=NEW.receipt_id AND r.type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
  AND e.type='EXPENSE')
  THEN RAISE(ABORT,'ALLOCATION_ENDPOINT_MISMATCH') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND NOT EXISTS(SELECT 1 FROM business_transaction r
  JOIN business_transaction e ON e.id=NEW.expense_id WHERE r.id=NEW.receipt_id
  AND r.is_deleted=0 AND e.is_deleted=0) THEN RAISE(ABORT,'ALLOCATION_ACTIVE_DELETED') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND (SELECT COALESCE(SUM(amount_minor),0)
  FROM v_effective_allocation WHERE receipt_id=NEW.receipt_id)>=(SELECT settlement_minor FROM business_transaction WHERE id=NEW.receipt_id)
  THEN RAISE(ABORT,'ALLOCATION_SOURCE_CAPACITY') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND (SELECT settlement_minor FROM business_transaction WHERE id=NEW.receipt_id)-
  (SELECT COALESCE(SUM(amount_minor),0) FROM v_effective_allocation WHERE receipt_id=NEW.receipt_id)<NEW.amount_minor
  THEN RAISE(ABORT,'ALLOCATION_SOURCE_CAPACITY') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND (SELECT type FROM business_transaction WHERE id=NEW.receipt_id)
  IN ('REIMBURSEMENT','AA_RECEIPT') AND NOT EXISTS(SELECT 1 FROM settlement_case sc
  WHERE sc.expense_id=NEW.expense_id AND sc.kind=CASE
  WHEN (SELECT type FROM business_transaction WHERE id=NEW.receipt_id)='REIMBURSEMENT' THEN 'REIMBURSEMENT' ELSE 'AA' END)
  THEN RAISE(ABORT,'ALLOCATION_SETTLEMENT_REQUIRED') END;
END;
-- statement
CREATE TRIGGER allocation_update_guard BEFORE UPDATE ON consumption_allocation BEGIN
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND NOT EXISTS(SELECT 1 FROM business_transaction r JOIN business_transaction e
  ON e.id=NEW.expense_id WHERE r.id=NEW.receipt_id AND r.type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
  AND e.type='EXPENSE')
  THEN RAISE(ABORT,'ALLOCATION_ENDPOINT_MISMATCH') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND NOT EXISTS(SELECT 1 FROM business_transaction r
  JOIN business_transaction e ON e.id=NEW.expense_id WHERE r.id=NEW.receipt_id
  AND r.is_deleted=0 AND e.is_deleted=0) THEN RAISE(ABORT,'ALLOCATION_ACTIVE_DELETED') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND (SELECT COALESCE(SUM(amount_minor),0)
  FROM v_effective_allocation WHERE receipt_id=NEW.receipt_id AND NOT(receipt_id=OLD.receipt_id AND expense_id=OLD.expense_id))
  >=(SELECT settlement_minor FROM business_transaction WHERE id=NEW.receipt_id)
  THEN RAISE(ABORT,'ALLOCATION_SOURCE_CAPACITY') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND (SELECT settlement_minor FROM business_transaction WHERE id=NEW.receipt_id)-
  (SELECT COALESCE(SUM(amount_minor),0) FROM v_effective_allocation
   WHERE receipt_id=NEW.receipt_id AND NOT(receipt_id=OLD.receipt_id AND expense_id=OLD.expense_id))<NEW.amount_minor
  THEN RAISE(ABORT,'ALLOCATION_SOURCE_CAPACITY') END;
 SELECT CASE WHEN NEW.link_state='ACTIVE' AND (SELECT type FROM business_transaction WHERE id=NEW.receipt_id)
  IN ('REIMBURSEMENT','AA_RECEIPT') AND NOT EXISTS(SELECT 1 FROM settlement_case sc
  WHERE sc.expense_id=NEW.expense_id AND sc.kind=CASE
  WHEN (SELECT type FROM business_transaction WHERE id=NEW.receipt_id)='REIMBURSEMENT' THEN 'REIMBURSEMENT' ELSE 'AA' END)
  THEN RAISE(ABORT,'ALLOCATION_SETTLEMENT_REQUIRED') END;
END;
-- statement
CREATE TRIGGER allocation_transaction_guard BEFORE UPDATE OF type,settlement_minor,is_deleted
 ON business_transaction WHEN NEW.is_deleted=0 BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM v_effective_allocation a WHERE a.receipt_id=NEW.id)
  AND (NEW.type NOT IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT') OR
  (SELECT COALESCE(SUM(amount_minor),0) FROM v_effective_allocation WHERE receipt_id=NEW.id)>NEW.settlement_minor)
  THEN RAISE(ABORT,'ALLOCATION_SOURCE_INVALID') END;
 SELECT CASE WHEN EXISTS(SELECT 1 FROM v_effective_allocation a
  WHERE a.expense_id=NEW.id AND NEW.type<>'EXPENSE')
  THEN RAISE(ABORT,'ALLOCATION_EXPENSE_INVALID') END;
END;
-- statement
CREATE INDEX ix_budget_category ON budget_plan(category_id);
-- statement
CREATE INDEX ix_budget_tag ON budget_plan(tag_id);
-- statement
CREATE INDEX ix_receipt_income_category ON receipt_income(category_id);
-- statement
CREATE TRIGGER receipt_income_insert_guard BEFORE INSERT ON receipt_income BEGIN
 SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM category WHERE id=NEW.category_id AND direction='INCOME')
  THEN RAISE(ABORT,'RECEIPT_INCOME_CATEGORY') END;
 SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM v_live_transaction t WHERE id=NEW.receipt_id
  AND type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
  AND settlement_minor - COALESCE((SELECT SUM(amount_minor) FROM v_effective_allocation WHERE receipt_id=t.id),0) >= NEW.amount_minor)
  THEN RAISE(ABORT,'RECEIPT_INCOME_CAPACITY') END;
END;
-- statement
CREATE TRIGGER receipt_income_update_guard BEFORE UPDATE ON receipt_income BEGIN
 SELECT RAISE(ABORT,'RECEIPT_INCOME_REPLACE_REQUIRED');
END;
-- statement
CREATE TRIGGER receipt_income_category_guard BEFORE UPDATE OF direction ON category
 WHEN NEW.direction<>OLD.direction AND EXISTS(SELECT 1 FROM receipt_income WHERE category_id=OLD.id)
 BEGIN SELECT RAISE(ABORT,'RECEIPT_INCOME_CATEGORY'); END;
-- statement
CREATE TRIGGER receipt_income_transaction_guard BEFORE UPDATE OF type,settlement_minor,is_deleted ON business_transaction
 WHEN NEW.is_deleted=0 AND EXISTS(SELECT 1 FROM receipt_income WHERE receipt_id=NEW.id AND
  (NEW.type NOT IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT') OR amount_minor>NEW.settlement_minor -
  COALESCE((SELECT SUM(amount_minor) FROM v_effective_allocation WHERE receipt_id=NEW.id),0)))
 BEGIN SELECT RAISE(ABORT,'RECEIPT_INCOME_CAPACITY'); END;
-- statement
CREATE TRIGGER receipt_income_allocation_insert BEFORE INSERT ON consumption_allocation
 WHEN NEW.link_state='ACTIVE' AND EXISTS(SELECT 1 FROM receipt_income WHERE receipt_id=NEW.receipt_id AND
  amount_minor>(SELECT settlement_minor FROM business_transaction WHERE id=NEW.receipt_id) -
  COALESCE((SELECT SUM(amount_minor) FROM v_effective_allocation WHERE receipt_id=NEW.receipt_id),0) - NEW.amount_minor)
 BEGIN SELECT RAISE(ABORT,'RECEIPT_INCOME_CAPACITY'); END;
-- statement
CREATE TRIGGER receipt_income_allocation_update BEFORE UPDATE ON consumption_allocation
 WHEN NEW.link_state='ACTIVE' AND EXISTS(SELECT 1 FROM receipt_income WHERE receipt_id=NEW.receipt_id AND
  amount_minor>(SELECT settlement_minor FROM business_transaction WHERE id=NEW.receipt_id) -
  COALESCE((SELECT SUM(amount_minor) FROM v_effective_allocation WHERE receipt_id=NEW.receipt_id AND NOT(receipt_id=OLD.receipt_id AND expense_id=OLD.expense_id)),0) - NEW.amount_minor)
 BEGIN SELECT RAISE(ABORT,'RECEIPT_INCOME_CAPACITY'); END;
