-- Ranger migration 002: the money model.
-- Run this ONCE in the Neon SQL Editor for the branch you are using, BEFORE restarting the
-- backend. The backend runs Hibernate in "validate" mode against Neon, so it will refuse to
-- start if this column is missing.
--
-- Safe to re-run: every statement is idempotent.
-- Back up the branch first if it contains data you care about.

BEGIN;

-- What the record actually is. Existing rows become 'SPEND'.
ALTER TABLE ranger_receipts
  ADD COLUMN IF NOT EXISTS kind VARCHAR(16) NOT NULL DEFAULT 'SPEND';

-- A refund points at the purchase it reverses. Deleting the purchase clears the link.
ALTER TABLE ranger_receipts
  ADD COLUMN IF NOT EXISTS related_receipt_id UUID
  REFERENCES ranger_receipts(id) ON DELETE SET NULL;

-- Rows created before this migration used the category to mark investments.
UPDATE ranger_receipts
   SET kind = 'INVESTMENT'
 WHERE category = 'INVESTMENT'
   AND kind = 'SPEND';

CREATE INDEX IF NOT EXISTS idx_receipt_owner_kind ON ranger_receipts(owner_uid, kind);
CREATE INDEX IF NOT EXISTS idx_receipt_related ON ranger_receipts(related_receipt_id);

COMMIT;
