BEGIN;
DROP INDEX IF EXISTS public.creator_payout_accounts_destination_fingerprint_uq;
CREATE UNIQUE INDEX creator_payout_accounts_destination_fingerprint_uq
  ON public.creator_payout_accounts(user_id,provider,destination_fingerprint);
COMMIT;
