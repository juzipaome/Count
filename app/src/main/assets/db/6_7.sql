ALTER TABLE business_transaction ADD COLUMN exclude_from_stats INTEGER NOT NULL DEFAULT 0 CHECK (typeof(exclude_from_stats) = 'integer' AND exclude_from_stats IN (0,1) AND (exclude_from_stats = 0 OR type IN ('EXPENSE','INCOME')));
-- statement
ALTER TABLE business_transaction ADD COLUMN exclude_from_budget INTEGER NOT NULL DEFAULT 0 CHECK (typeof(exclude_from_budget) = 'integer' AND exclude_from_budget IN (0,1) AND (exclude_from_budget = 0 OR type = 'EXPENSE'));
-- statement
DROP VIEW v_expense_components;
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
    typeof(COALESCE(c.aa_minor,0)) AS aa_storage_type,
    t.exclude_from_stats,
    t.exclude_from_budget
FROM v_live_transaction t LEFT JOIN credit c ON c.expense_id=t.id
LEFT JOIN settlement s ON s.expense_id=t.id
LEFT JOIN restoration_conflict rc ON rc.expense_id=t.id WHERE t.type='EXPENSE';
