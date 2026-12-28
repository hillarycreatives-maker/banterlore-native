BEGIN;
REVOKE INSERT,UPDATE,DELETE ON TABLE public.creator_payout_accounts FROM anon,authenticated;
COMMIT;
