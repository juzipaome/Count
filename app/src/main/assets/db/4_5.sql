ALTER TABLE settlement_case ADD COLUMN auto_closed INTEGER NOT NULL DEFAULT 0 CHECK(auto_closed IN (0,1));
-- statement
CREATE TABLE receipt_income (
 receipt_id INTEGER NOT NULL PRIMARY KEY REFERENCES business_transaction(id) ON DELETE CASCADE,
 category_id INTEGER NOT NULL REFERENCES category(id) ON DELETE RESTRICT,
 amount_minor INTEGER NOT NULL CHECK(typeof(amount_minor)='integer' AND amount_minor>0)
);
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
