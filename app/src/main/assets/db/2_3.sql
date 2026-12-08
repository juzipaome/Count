CREATE TABLE settlement_case (
 expense_id INTEGER NOT NULL REFERENCES business_transaction(id) ON DELETE CASCADE,
 kind TEXT NOT NULL CHECK(kind IN ('REIMBURSEMENT','AA')),
 status TEXT NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','CLOSED')),
 expected_receipt_minor INTEGER CHECK(expected_receipt_minor IS NULL OR (expected_receipt_minor>=0 AND typeof(expected_receipt_minor)='integer')),
 closed_at INTEGER,
 note TEXT,
 version INTEGER NOT NULL DEFAULT 1 CHECK(version>=1),
 PRIMARY KEY(expense_id,kind),
 CHECK((status='OPEN' AND closed_at IS NULL) OR (status='CLOSED' AND closed_at IS NOT NULL))
);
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
SELECT t.id AS expense_id, t.category_id, t.settlement_currency AS currency_code,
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
  AND e.type='EXPENSE' AND r.settlement_currency=e.settlement_currency)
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
  AND e.type='EXPENSE' AND r.settlement_currency=e.settlement_currency)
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
CREATE TRIGGER allocation_transaction_guard BEFORE UPDATE OF type,settlement_minor,settlement_currency,is_deleted
 ON business_transaction WHEN NEW.is_deleted=0 BEGIN
 SELECT CASE WHEN EXISTS(SELECT 1 FROM v_effective_allocation a WHERE a.receipt_id=NEW.id)
  AND (NEW.type NOT IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT') OR
  EXISTS(SELECT 1 FROM v_effective_allocation a JOIN business_transaction e ON e.id=a.expense_id
    WHERE a.receipt_id=NEW.id AND e.settlement_currency<>NEW.settlement_currency) OR
  (SELECT COALESCE(SUM(amount_minor),0) FROM v_effective_allocation WHERE receipt_id=NEW.id)>NEW.settlement_minor)
  THEN RAISE(ABORT,'ALLOCATION_SOURCE_INVALID') END;
 SELECT CASE WHEN EXISTS(SELECT 1 FROM v_effective_allocation a JOIN business_transaction r ON r.id=a.receipt_id
  WHERE a.expense_id=NEW.id AND (NEW.type<>'EXPENSE' OR NEW.settlement_currency<>r.settlement_currency))
  THEN RAISE(ABORT,'ALLOCATION_EXPENSE_INVALID') END;
END;
