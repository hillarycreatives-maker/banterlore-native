-- ============================================================================
-- Stop 1: server-authoritative verified coin payments with money snapshots
-- ============================================================================
-- Deployment order: apply this migration BEFORE deploying the updated
-- verify-coin-payment Edge Function (it calls credit_verified_coin_payment_v2).
-- The old credit_verified_coins RPC is left in place for backward
-- compatibility; the updated Edge Function no longer calls it.
--
-- Before applying, verify (live schema drift is known in this project):
--   1. public.payment_transactions, public.coin_transactions, public.wallets,
--      public.platform_economy_settings and public.bl_exchange_rates exist
--      with the columns used below (checked against live generated types
--      2026-12-30; coin_transactions has NO status column live).
--   2. No duplicate paystack_reference values exist in payment_transactions
--      or coin_transactions, or the unique indexes below will fail loudly.
--   3. platform_economy_settings.coin_to_ksh is the intended KES value of
--      1 coin (0.5 reproduces the historical 1 KES = 2 coins packs), and an
--      active, effective KES row exists in bl_exchange_rates before any USD
--      charge is credited (configured_rate = KES per 1 USD).
--   4. profiles.id / profiles.user_id mapping for purchasing users: payment
--      and coin rows reference profiles(id); wallets reference auth user id.
--
-- Rollback: redeploy the previous verify-coin-payment function first, then
-- DROP FUNCTION public.credit_verified_coin_payment_v2(uuid,text,text,bigint);
-- Snapshot columns/indexes are additive and can stay; drop them only after
-- confirming no snapshot rows need to be kept for reconciliation.
-- ============================================================================

BEGIN;

-- 1. Snapshot columns on the existing payment ledger (additive, nullable so
--    legacy rows remain valid).
ALTER TABLE public.payment_transactions
  ADD COLUMN IF NOT EXISTS charged_currency text
    CHECK (charged_currency IS NULL OR charged_currency IN ('KES', 'USD')),
  ADD COLUMN IF NOT EXISTS charged_amount_minor bigint
    CHECK (charged_amount_minor IS NULL OR charged_amount_minor > 0),
  ADD COLUMN IF NOT EXISTS exchange_rate_to_kes numeric(24, 10)
    CHECK (exchange_rate_to_kes IS NULL OR exchange_rate_to_kes > 0),
  ADD COLUMN IF NOT EXISTS exchange_rate_id uuid
    REFERENCES public.bl_exchange_rates (id),
  ADD COLUMN IF NOT EXISTS coin_to_ksh numeric(24, 10)
    CHECK (coin_to_ksh IS NULL OR coin_to_ksh > 0),
  ADD COLUMN IF NOT EXISTS purpose text;

COMMENT ON COLUMN public.payment_transactions.charged_currency IS
  'Currency actually charged by Paystack (KES/USD), snapshotted at credit time.';
COMMENT ON COLUMN public.payment_transactions.charged_amount_minor IS
  'Verified Paystack amount in minor units (cents), snapshotted at credit time.';
COMMENT ON COLUMN public.payment_transactions.exchange_rate_to_kes IS
  'KES per 1 unit of charged_currency used for this credit (1 for KES; active KES configured_rate for USD).';
COMMENT ON COLUMN public.payment_transactions.coin_to_ksh IS
  'platform_economy_settings.coin_to_ksh (KES per 1 coin) used for this credit.';

-- 2. One credit per Paystack reference, enforced by the database.
CREATE UNIQUE INDEX IF NOT EXISTS idx_payment_transactions_unique_paystack_ref
  ON public.payment_transactions (paystack_reference);

CREATE UNIQUE INDEX IF NOT EXISTS idx_coin_transactions_unique_paystack_ref
  ON public.coin_transactions (paystack_reference)
  WHERE paystack_reference IS NOT NULL AND trim(paystack_reference) <> '';

-- 3. Atomic, idempotent, server-derived coin crediting (service_role only).
--    Inputs are verified facts only: who paid, the reference, and what
--    Paystack actually charged. Base KES and coins are derived here from the
--    active exchange rate and coin value; caller-supplied amount_ksh/coins
--    never reach this function.
CREATE OR REPLACE FUNCTION public.credit_verified_coin_payment_v2(
  p_user_id uuid,
  p_paystack_reference text,
  p_charged_currency text,
  p_charged_amount_minor bigint
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_ref text := NULLIF(trim(COALESCE(p_paystack_reference, '')), '');
  v_currency text := upper(NULLIF(trim(COALESCE(p_charged_currency, '')), ''));
  v_profile_id uuid;
  v_existing public.payment_transactions%ROWTYPE;
  v_legacy_coin public.coin_transactions%ROWTYPE;
  v_coin_to_ksh numeric;
  v_rate_to_kes numeric;
  v_rate_id uuid;
  v_base_kes numeric;
  v_coins numeric;
  v_balance numeric;
BEGIN
  IF COALESCE(auth.role(), '') <> 'service_role'
     AND session_user NOT IN ('postgres', 'supabase_admin') THEN
    RAISE EXCEPTION 'Server-side verification required' USING ERRCODE = '42501';
  END IF;

  IF p_user_id IS NULL OR v_ref IS NULL
     OR v_currency NOT IN ('KES', 'USD')
     OR p_charged_amount_minor IS NULL OR p_charged_amount_minor <= 0 THEN
    RAISE EXCEPTION 'Invalid verified coin payment parameters' USING ERRCODE = '22023';
  END IF;

  -- Serialize concurrent verifications of the same reference.
  PERFORM pg_advisory_xact_lock(hashtext('coin_payment:' || v_ref));

  SELECT p.id INTO v_profile_id
  FROM public.profiles p
  WHERE p.id = p_user_id OR p.user_id = p_user_id
  ORDER BY (p.id = p_user_id) DESC
  LIMIT 1;
  IF v_profile_id IS NULL THEN
    RAISE EXCEPTION 'Purchasing profile not found' USING ERRCODE = '22023';
  END IF;

  -- Replay: same reference + same user/charge returns the stored snapshot
  -- without crediting again, even if rates have since changed.
  SELECT * INTO v_existing
  FROM public.payment_transactions
  WHERE paystack_reference = v_ref
  FOR UPDATE;
  IF FOUND THEN
    IF v_existing.user_id NOT IN (p_user_id, v_profile_id)
       OR v_existing.charged_currency IS DISTINCT FROM v_currency
       OR v_existing.charged_amount_minor IS DISTINCT FROM p_charged_amount_minor THEN
      RAISE EXCEPTION 'Paystack reference already used for a different payment'
        USING ERRCODE = '23505';
    END IF;
    SELECT COALESCE(balance, 0) INTO v_balance
    FROM public.wallets WHERE user_id = p_user_id LIMIT 1;
    RETURN jsonb_build_object(
      'success', true,
      'deduplicated', true,
      'coins', v_existing.coins_credited,
      'balance', COALESCE(v_balance, 0),
      'base_amount_kes', v_existing.amount_kes,
      'charged_currency', v_existing.charged_currency,
      'charged_amount_minor', v_existing.charged_amount_minor
    );
  END IF;

  -- Legacy credit without a payment snapshot: never credit twice.
  SELECT * INTO v_legacy_coin
  FROM public.coin_transactions
  WHERE paystack_reference = v_ref
  LIMIT 1;
  IF FOUND THEN
    IF v_legacy_coin.user_id NOT IN (p_user_id, v_profile_id) THEN
      RAISE EXCEPTION 'Paystack reference already used for a different payment'
        USING ERRCODE = '23505';
    END IF;
    SELECT COALESCE(balance, 0) INTO v_balance
    FROM public.wallets WHERE user_id = p_user_id LIMIT 1;
    RETURN jsonb_build_object(
      'success', true,
      'deduplicated', true,
      'coins', v_legacy_coin.amount,
      'balance', COALESCE(v_balance, 0),
      'base_amount_kes', NULL,
      'charged_currency', v_currency,
      'charged_amount_minor', p_charged_amount_minor
    );
  END IF;

  -- Derive from server configuration only. Fail closed if unset.
  SELECT coin_to_ksh INTO v_coin_to_ksh
  FROM public.platform_economy_settings
  ORDER BY id
  LIMIT 1;
  IF v_coin_to_ksh IS NULL OR v_coin_to_ksh <= 0 THEN
    RAISE EXCEPTION 'Coin value is not configured' USING ERRCODE = '22023';
  END IF;

  IF v_currency = 'KES' THEN
    v_rate_to_kes := 1;
    v_rate_id := NULL;
  ELSE
    -- bl_exchange_rates: base_currency='USD', configured_rate is currency
    -- units per 1 USD, so the KES row is KES per 1 USD.
    SELECT r.id, r.configured_rate INTO v_rate_id, v_rate_to_kes
    FROM public.bl_exchange_rates r
    JOIN public.bl_currency_catalog c
      ON c.currency_code = r.currency_code AND c.is_active
    WHERE r.base_currency = 'USD'
      AND r.currency_code = 'KES'
      AND r.is_active
      AND r.effective_at <= now()
    ORDER BY r.effective_at DESC
    LIMIT 1;
    IF v_rate_to_kes IS NULL OR v_rate_to_kes <= 0 THEN
      RAISE EXCEPTION 'No active USD exchange rate' USING ERRCODE = '22023';
    END IF;
  END IF;

  -- Rounding: base KES to 2dp, coins to 2dp (existing wallet precision).
  v_base_kes := round((p_charged_amount_minor::numeric / 100) * v_rate_to_kes, 2);
  v_coins := round(v_base_kes / v_coin_to_ksh, 2);
  IF v_base_kes <= 0 OR v_coins <= 0 THEN
    RAISE EXCEPTION 'Payment amount is too small to credit coins' USING ERRCODE = '22023';
  END IF;

  INSERT INTO public.payment_transactions (
    user_id, paystack_reference, amount_kes, coins_credited, status,
    charged_currency, charged_amount_minor, exchange_rate_to_kes,
    exchange_rate_id, coin_to_ksh, purpose, metadata
  ) VALUES (
    v_profile_id, v_ref, v_base_kes, v_coins, 'completed',
    v_currency, p_charged_amount_minor, v_rate_to_kes,
    v_rate_id, v_coin_to_ksh, 'coin_purchase',
    jsonb_build_object(
      'source', 'verify-coin-payment',
      'auth_user_id', p_user_id,
      'charged_currency', v_currency,
      'charged_amount_minor', p_charged_amount_minor,
      'exchange_rate_to_kes', v_rate_to_kes,
      'coin_to_ksh', v_coin_to_ksh,
      'base_amount_kes', v_base_kes,
      'coins_credited', v_coins
    )
  );

  INSERT INTO public.wallets (user_id, balance)
  VALUES (p_user_id, v_coins)
  ON CONFLICT (user_id)
  DO UPDATE SET balance = round((COALESCE(public.wallets.balance, 0) + v_coins)::numeric, 2),
                updated_at = now()
  RETURNING balance INTO v_balance;

  INSERT INTO public.coin_transactions (
    user_id, amount, transaction_type, paystack_reference, description
  ) VALUES (
    v_profile_id, v_coins, 'coin_purchase', v_ref,
    'Coin top-up · ' || v_currency || ' ' ||
      to_char(p_charged_amount_minor::numeric / 100, 'FM999999999990.00') ||
      ' (KES ' || to_char(v_base_kes, 'FM999999999990.00') || ')'
  );

  RETURN jsonb_build_object(
    'success', true,
    'deduplicated', false,
    'coins', v_coins,
    'balance', COALESCE(v_balance, 0),
    'base_amount_kes', v_base_kes,
    'charged_currency', v_currency,
    'charged_amount_minor', p_charged_amount_minor
  );
END;
$$;

REVOKE ALL ON FUNCTION public.credit_verified_coin_payment_v2(uuid, text, text, bigint)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.credit_verified_coin_payment_v2(uuid, text, text, bigint)
  TO service_role;

COMMIT;

NOTIFY pgrst, 'reload schema';
