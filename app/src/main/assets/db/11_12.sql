ALTER TABLE settlement_case ADD COLUMN aa_participants INTEGER
CHECK (aa_participants IS NULL OR (
    kind = 'AA' AND typeof(aa_participants) = 'integer'
    AND aa_participants BETWEEN 2 AND 2147483647
    AND expected_receipt_minor IS NOT NULL AND expected_receipt_minor > 0
    AND expected_receipt_minor % (aa_participants - 1) = 0
));
