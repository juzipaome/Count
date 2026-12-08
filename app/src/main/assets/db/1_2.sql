CREATE TABLE debt_case (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    direction TEXT NOT NULL CHECK (direction IN ('LEND','BORROW')),
    counterparty TEXT,
    note TEXT,
    status TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1)
);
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
    settlement_currency TEXT NOT NULL REFERENCES currency_unit(code) ON DELETE RESTRICT,
    original_minor INTEGER,
    original_currency TEXT REFERENCES currency_unit(code) ON DELETE RESTRICT,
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
    CHECK ((original_minor IS NULL AND original_currency IS NULL)
        OR (original_minor IS NOT NULL AND original_currency IS NOT NULL
            AND original_minor > 0)),
    CHECK (fee_parent_id IS NULL OR fee_parent_id <> id),
    CHECK (typeof(settlement_minor) = 'integer'),
    CHECK (original_minor IS NULL OR typeof(original_minor) = 'integer'),
    CHECK (typeof(discount_minor) = 'integer' AND typeof(fee_minor) = 'integer')
);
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
CREATE TABLE transaction_item (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    transaction_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
    line_no INTEGER NOT NULL CHECK (line_no >= 1),
    product_name TEXT NOT NULL CHECK (length(trim(product_name)) > 0),
    quantity_text TEXT,
    observed_original_minor INTEGER
        CHECK (observed_original_minor IS NULL OR observed_original_minor >= 0),
    observed_settlement_minor INTEGER
        CHECK (observed_settlement_minor IS NULL OR observed_settlement_minor >= 0),
    suggested_category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    category_id INTEGER REFERENCES category(id) ON DELETE RESTRICT,
    source TEXT NOT NULL CHECK (source IN ('MANUAL','RULE','AI','IMPORT')),
    note TEXT,
    CHECK (observed_original_minor IS NULL OR typeof(observed_original_minor) = 'integer'),
    CHECK (observed_settlement_minor IS NULL OR typeof(observed_settlement_minor) = 'integer')
);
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
CREATE INDEX ix_tx_settlement_currency ON business_transaction(settlement_currency);
-- statement
CREATE INDEX ix_tx_original_currency ON business_transaction(original_currency);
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
    t.occurred_at, t.type AS business_type, t.settlement_currency AS currency_code
    FROM account_entry e JOIN v_live_transaction t ON t.id = e.transaction_id;
-- statement
CREATE TRIGGER referenced_account_currency BEFORE UPDATE OF currency_code ON account
WHEN NEW.currency_code<>OLD.currency_code AND EXISTS(SELECT 1 FROM account_entry WHERE account_id=OLD.id)
BEGIN SELECT RAISE(ABORT,'ACCOUNT_CURRENCY_REFERENCED'); END;
-- statement
CREATE TRIGGER referenced_account_opening BEFORE UPDATE OF opening_minor,opening_at ON account
WHEN (NEW.opening_minor<>OLD.opening_minor OR NEW.opening_at<>OLD.opening_at)
 AND EXISTS(SELECT 1 FROM account_entry WHERE account_id=OLD.id)
 AND NOT (NEW.opening_at<OLD.opening_at AND NEW.version=OLD.version+1 AND typeof(NEW.version)='integer')
BEGIN SELECT RAISE(ABORT,'ACCOUNT_OPENING_REQUIRES_CONFIRMED_MOVE'); END;
-- statement
DROP TRIGGER currency_unit_immutable;
-- statement
CREATE TRIGGER currency_unit_immutable BEFORE UPDATE ON currency_unit
WHEN (NEW.code<>OLD.code OR NEW.minor_unit<>OLD.minor_unit) AND (
 EXISTS(SELECT 1 FROM account WHERE currency_code=OLD.code) OR
 EXISTS(SELECT 1 FROM business_transaction WHERE settlement_currency=OLD.code OR original_currency=OLD.code))
BEGIN SELECT RAISE(ABORT,'REFERENCED_CURRENCY_IS_IMMUTABLE'); END;
-- statement
CREATE TRIGGER referenced_category_direction BEFORE UPDATE OF direction ON category
WHEN NEW.direction<>OLD.direction AND (
 EXISTS(SELECT 1 FROM business_transaction WHERE category_id=OLD.id) OR
 EXISTS(SELECT 1 FROM transaction_item WHERE category_id=OLD.id OR suggested_category_id=OLD.id))
BEGIN SELECT RAISE(ABORT,'CATEGORY_DIRECTION_REFERENCED'); END;
-- statement
CREATE TRIGGER entry_insert_guard BEFORE INSERT ON account_entry BEGIN
 SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM account a JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE a.id=NEW.account_id AND a.nature='ASSET' AND a.currency_code=t.settlement_currency
 AND ((t.type='TRANSFER' AND ((NEW.role='TRANSFER_OUT' AND NEW.delta_minor=-t.settlement_minor)
 OR (NEW.role='TRANSFER_IN' AND NEW.delta_minor=t.settlement_minor)))
 OR (NEW.role='SINGLE' AND ((t.type IN ('EXPENSE','LOAN_LEND','LOAN_REPAY') AND NEW.delta_minor=-t.settlement_minor)
 OR (t.type IN ('INCOME','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT','LOAN_COLLECT','LOAN_BORROW') AND NEW.delta_minor=t.settlement_minor)))))
 THEN RAISE(ABORT,'ENTRY_CURRENCY_ROLE_OR_AMOUNT_MISMATCH') END;
END;
-- statement
CREATE TRIGGER entry_update_guard BEFORE UPDATE ON account_entry BEGIN
 SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM account a JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE a.id=NEW.account_id AND a.nature='ASSET' AND a.currency_code=t.settlement_currency
 AND ((t.type='TRANSFER' AND ((NEW.role='TRANSFER_OUT' AND NEW.delta_minor=-t.settlement_minor)
 OR (NEW.role='TRANSFER_IN' AND NEW.delta_minor=t.settlement_minor)))
 OR (NEW.role='SINGLE' AND ((t.type IN ('EXPENSE','LOAN_LEND','LOAN_REPAY') AND NEW.delta_minor=-t.settlement_minor)
 OR (t.type IN ('INCOME','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT','LOAN_COLLECT','LOAN_BORROW') AND NEW.delta_minor=t.settlement_minor)))))
 THEN RAISE(ABORT,'ENTRY_CURRENCY_ROLE_OR_AMOUNT_MISMATCH') END;
END;
-- statement
CREATE TRIGGER transaction_financial_update BEFORE UPDATE OF type,settlement_minor,settlement_currency ON business_transaction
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
 SELECT CASE WHEN NEW.observed_original_minor IS NOT NULL AND NOT EXISTS(
 SELECT 1 FROM business_transaction WHERE id=NEW.transaction_id AND original_currency IS NOT NULL AND original_minor IS NOT NULL)
 THEN RAISE(ABORT,'ITEM_ORIGINAL_REQUIRES_TRANSACTION_ORIGINAL') END;
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category c JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE c.id IN (NEW.category_id,NEW.suggested_category_id) AND c.direction<>CASE WHEN t.type='INCOME' THEN 'INCOME' ELSE 'EXPENSE' END)
 THEN RAISE(ABORT,'ITEM_CATEGORY_DIRECTION') END;
END;

-- statement
CREATE TRIGGER item_update_guard BEFORE UPDATE ON transaction_item BEGIN
 SELECT CASE WHEN NEW.observed_original_minor IS NOT NULL AND NOT EXISTS(
 SELECT 1 FROM business_transaction WHERE id=NEW.transaction_id AND original_currency IS NOT NULL AND original_minor IS NOT NULL)
 THEN RAISE(ABORT,'ITEM_ORIGINAL_REQUIRES_TRANSACTION_ORIGINAL') END;
 SELECT CASE WHEN EXISTS(SELECT 1 FROM category c JOIN business_transaction t ON t.id=NEW.transaction_id
 WHERE c.id IN (NEW.category_id,NEW.suggested_category_id) AND c.direction<>CASE WHEN t.type='INCOME' THEN 'INCOME' ELSE 'EXPENSE' END)
 THEN RAISE(ABORT,'ITEM_CATEGORY_DIRECTION') END;
END;
