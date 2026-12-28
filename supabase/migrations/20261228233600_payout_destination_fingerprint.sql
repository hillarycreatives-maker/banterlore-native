BEGIN;
ALTER TABLE public.creator_payout_accounts
  ADD COLUMN IF NOT EXISTS destination_fingerprint text;
CREATE UNIQUE INDEX IF NOT EXISTS creator_payout_accounts_destination_fingerprint_uq
  ON public.creator_payout_accounts(user_id,provider,destination_fingerprint)
  WHERE destination_fingerprint IS NOT NULL;
COMMIT;
