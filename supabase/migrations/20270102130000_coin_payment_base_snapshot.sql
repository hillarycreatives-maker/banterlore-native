-- Coin purchase fee fix (2027-01-02).
--
-- Bug: Hillary selected KES 10 (= 20 coins at coin_to_ksh 0.5), Paystack
-- charged KES 11 including its customer-borne fee, and verify credited
-- 22 coins because coins were derived from Paystack's gross verified
-- amount (amount = requested/base + fee).
--
-- Fix: coins must snapshot the selected pack/base amount at checkout
-- initiation. The fee/gross must never create coins.
--   * init-coin-payment calls create_coin_payment_snapshot() BEFORE
--     opening Paystack checkout: a pending payment_transactions row
--     snapshots base_amount_kes, selected_coins and coin_to_ksh.
--   * verify-coin-payment calls credit_verified_coin_payment_v3() with
--     Paystack's gross amount, requested_amount and fees. With a
--     snapshot, exactly selected_coins are credited; gross only has to
--     cover the base (gross - base is recorded as the fee).
--   * Legacy checkouts with no snapshot (initiated before this fix)
--     derive coins from Paystack requested_amount (the base amount
--     requested at initialize, before any customer-borne fee), never
--     from gross when requested_amount is present and lower.
--   * credit_verified_coin_payment_v2() is kept as a wrapper so any
--     not-yet-updated caller still benefits from the snapshot.
--   * Replay of a completed reference returns the stored snapshot and
--     never credits twice.
--
-- No existing rows or balances are modified by this migration. The one
-- completed row that over-credited (22 instead of 20) is left untouched
-- pending Hillary's decision on a correction.

ALTER TABLE public.payment_transactions
  ADD COLUMN IF NOT EXISTS base_amount_kes numeric,
  ADD COLUMN IF NOT EXISTS selected_coins numeric,
  ADD COLUMN IF NOT EXISTS requested_amount_minor bigint,
  ADD COLUMN IF NOT EXISTS fee_amount_minor bigint;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                 WHERE conname = 'payment_transactions_base_amount_kes_check'
                   AND conrelid = 'public.payment_transactions'::regclass) THEN
    ALTER TABLE public.payment_transactions
      ADD CONSTRAINT payment_transactions_base_amount_kes_check
      CHECK (base_amount_kes IS NULL OR base_amount_kes > 0);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                 WHERE conname = 'payment_transactions_selected_coins_check'
                   AND conrelid = 'public.payment_transactions'::regclass) THEN
    ALTER TABLE public.payment_transactions
      ADD CONSTRAINT payment_transactions_selected_coins_check
      CHECK (selected_coins IS NULL OR selected_coins > 0);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                 WHERE conname = 'payment_transactions_requested_amount_minor_check'
                   AND conrelid = 'public.payment_transactions'::regclass) THEN
    ALTER TABLE public.payment_transactions
      ADD CONSTRAINT payment_transactions_requested_amount_minor_check
      CHECK (requested_amount_minor IS NULL OR requested_amount_minor > 0);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                 WHERE conname = 'payment_transactions_fee_amount_minor_check'
                   AND conrelid = 'public.payment_transactions'::regclass) THEN
    ALTER TABLE public.payment_transactions
      ADD CONSTRAINT payment_transactions_fee_amount_minor_check
      CHECK (fee_amount_minor IS NULL OR fee_amount_minor >= 0);
  END IF;
END $$;

-- ---------------------------------------------------------------------
-- Snapshot the selected base amount + coins before checkout opens.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.create_coin_payment_snapshot(
  p_user_id uuid,
  p_paystack_reference text,
  p_base_amount_kes numeric
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
DECLARE
  v_ref text := NULLIF(trim(COALESCE(p_paystack_reference, '')), '');
  v_base_kes numeric := round(COALESCE(p_base_amount_kes, 0), 2);
  v_profile_id uuid;
  v_existing public.payment_transactions%ROWTYPE;
  v_coin_to_ksh numeric;
  v_coins numeric;
BEGIN
  IF COALESCE(auth.role(), '') <> 'service_role'
     AND session_user NOT IN ('postgres', 'supabase_admin') THEN
    RAISE EXCEPTION 'Server-side verification required' USING ERRCODE = '42501';
  END IF;

  IF p_user_id IS NULL OR v_ref IS NULL
     OR v_base_kes < 5 OR v_base_kes > 100000 THEN
    RAISE EXCEPTION 'Invalid coin payment snapshot parameters' USING ERRCODE = '22023';
  END IF;

  PERFORM pg_advisory_xact_lock(hashtext('coin_payment:' || v_ref));

  SELECT p.id INTO v_profile_id
  FROM public.profiles p
  WHERE p.id = p_user_id OR p.user_id = p_user_id
  ORDER BY (p.id = p_user_id) DESC
  LIMIT 1;
  IF v_profile_id IS NULL THEN
    RAISE EXCEPTION 'Purchasing profile not found' USING ERRCODE = '22023';
  END IF;

  SELECT * INTO v_existing
  FROM public.payment_transactions
  WHERE paystack_reference = v_ref
  FOR UPDATE;
  IF FOUND THEN
    IF v_existing.user_id NOT IN (p_user_id, v_profile_id)
       OR v_existing.status IS DISTINCT FROM 'pending'
       OR v_existing.base_amount_kes IS DISTINCT FROM v_base_kes
       OR v_existing.selected_coins IS NULL THEN
      RAISE EXCEPTION 'Paystack reference already used for a different payment'
        USING ERRCODE = '23505';
    END IF;
    RETURN jsonb_build_object(
      'success', true,
      'deduplicated', true,
      'reference', v_ref,
      'base_amount_kes', v_existing.base_amount_kes,
      'selected_coins', v_existing.selected_coins,
      'coins', v_existing.selected_coins,
      'coin_to_ksh', v_existing.coin_to_ksh
    );
  END IF;

  SELECT coin_to_ksh INTO v_coin_to_ksh
  FROM public.platform_economy_settings
  ORDER BY id
  LIMIT 1;
  IF v_coin_to_ksh IS NULL OR v_coin_to_ksh <= 0 THEN
    RAISE EXCEPTION 'Coin value is not configured' USING ERRCODE = '22023';
  END IF;

  v_coins := round(v_base_kes / v_coin_to_ksh, 2);
  IF v_coins <= 0 THEN
    RAISE EXCEPTION 'Payment amount is too small to credit coins' USING ERRCODE = '22023';
  END IF;

  INSERT INTO public.payment_transactions (
    user_id, paystack_reference, amount_kes, coins_credited, status,
    charged_currency, charged_amount_minor, exchange_rate_to_kes,
    exchange_rate_id, coin_to_ksh, purpose, metadata,
    base_amount_kes, selected_coins, requested_amount_minor, fee_amount_minor
  ) VALUES (
    v_profile_id, v_ref, v_base_kes, 0, 'pending',
    'KES', NULL, 1,
    NULL, v_coin_to_ksh, 'coin_purchase',
    jsonb_build_object(
      'source', 'init-coin-payment',
      'auth_user_id', p_user_id,
      'base_amount_kes', v_base_kes,
      'selected_coins', v_coins,
      'coin_to_ksh', v_coin_to_ksh,
      'snapshot', true
    ),
    v_base_kes, v_coins, round(v_base_kes * 100)::bigint, NULL
  );

  RETURN jsonb_build_object(
    'success', true,
    'deduplicated', false,
    'reference', v_ref,
    'base_amount_kes', v_base_kes,
    'selected_coins', v_coins,
    'coins', v_coins,
    'coin_to_ksh', v_coin_to_ksh
  );
END;
$function$;

REVOKE ALL ON FUNCTION public.create_coin_payment_snapshot(uuid, text, numeric)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.create_coin_payment_snapshot(uuid, text, numeric)
  TO service_role;

-- ---------------------------------------------------------------------
-- Credit a verified payment. Gross includes any customer-borne fee and
-- must never create coins: snapshot selected_coins win; otherwise the
-- Paystack requested_amount (base) wins over gross.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.credit_verified_coin_payment_v3(
  p_user_id uuid,
  p_paystack_reference text,
  p_charged_currency text,
  p_gross_amount_minor bigint,
  p_requested_amount_minor bigint DEFAULT NULL,
  p_fees_minor bigint DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
DECLARE
  v_ref text := NULLIF(trim(COALESCE(p_paystack_reference, '')), '');
  v_currency text := upper(NULLIF(trim(COALESCE(p_charged_currency, '')), ''));
  v_profile_id uuid;
  v_existing public.payment_transactions%ROWTYPE;
  v_legacy_coin public.coin_transactions%ROWTYPE;
  v_coin_to_ksh numeric;
  v_rate_to_kes numeric;
  v_rate_id uuid;
  v_base_minor bigint;
  v_effective_minor bigint;
  v_fee_minor bigint;
  v_base_kes numeric;
  v_coins numeric;
  v_balance numeric;
  v_description text;
BEGIN
  IF COALESCE(auth.role(), '') <> 'service_role'
     AND session_user NOT IN ('postgres', 'supabase_admin') THEN
    RAISE EXCEPTION 'Server-side verification required' USING ERRCODE = '42501';
  END IF;

  IF p_user_id IS NULL OR v_ref IS NULL
     OR v_currency NOT IN ('KES', 'USD')
     OR p_gross_amount_minor IS NULL OR p_gross_amount_minor <= 0
     OR (p_requested_amount_minor IS NOT NULL AND p_requested_amount_minor <= 0)
     OR (p_fees_minor IS NOT NULL AND p_fees_minor < 0) THEN
    RAISE EXCEPTION 'Invalid verified coin payment parameters' USING ERRCODE = '22023';
  END IF;

  PERFORM pg_advisory_xact_lock(hashtext('coin_payment:' || v_ref));

  SELECT p.id INTO v_profile_id
  FROM public.profiles p
  WHERE p.id = p_user_id OR p.user_id = p_user_id
  ORDER BY (p.id = p_user_id) DESC
  LIMIT 1;
  IF v_profile_id IS NULL THEN
    RAISE EXCEPTION 'Purchasing profile not found' USING ERRCODE = '22023';
  END IF;

  SELECT * INTO v_existing
  FROM public.payment_transactions
  WHERE paystack_reference = v_ref
  FOR UPDATE;

  IF FOUND THEN
    IF v_existing.user_id NOT IN (p_user_id, v_profile_id) THEN
      RAISE EXCEPTION 'Paystack reference already used for a different payment'
        USING ERRCODE = '23505';
    END IF;

    -- Replay of a completed payment: stored snapshot, no second credit,
    -- even if rates/coin value have since changed.
    IF v_existing.status = 'completed' THEN
      IF (v_existing.charged_currency IS NOT NULL
            AND v_existing.charged_currency IS DISTINCT FROM v_currency)
         OR (v_existing.charged_amount_minor IS NOT NULL
            AND v_existing.charged_amount_minor IS DISTINCT FROM p_gross_amount_minor) THEN
        RAISE EXCEPTION 'Paystack reference already used for a different payment'
          USING ERRCODE = '23505';
      END IF;
      SELECT COALESCE(balance, 0) INTO v_balance
      FROM public.wallets WHERE user_id = p_user_id LIMIT 1;
      RETURN jsonb_build_object(
        'success', true,
        'deduplicated', true,
        'coins', v_existing.coins_credited,
        'selected_coins', v_existing.selected_coins,
        'balance', COALESCE(v_balance, 0),
        'base_amount_kes', COALESCE(v_existing.base_amount_kes, v_existing.amount_kes),
        'charged_currency', v_existing.charged_currency,
        'charged_amount_minor', v_existing.charged_amount_minor,
        'gross_amount_minor', v_existing.charged_amount_minor,
        'requested_amount_minor', v_existing.requested_amount_minor,
        'fee_amount_minor', v_existing.fee_amount_minor
      );
    END IF;

    IF v_existing.purpose IS NOT NULL
       AND v_existing.purpose <> 'coin_purchase' THEN
      RAISE EXCEPTION 'Transaction is not a coin purchase' USING ERRCODE = '42501';
    END IF;

    -- Snapshot path: credit exactly the selected coins. Gross may be
    -- higher (customer-borne fee) but must at least cover the base, and
    -- Paystack's requested_amount must match the snapshot base.
    IF v_existing.selected_coins IS NOT NULL
       AND v_existing.base_amount_kes IS NOT NULL THEN
      IF v_currency <> 'KES' THEN
        RAISE EXCEPTION 'Snapshot currency mismatch' USING ERRCODE = '22023';
      END IF;
      v_base_minor := round(v_existing.base_amount_kes * 100)::bigint;
      IF p_requested_amount_minor IS NOT NULL
         AND p_requested_amount_minor <> v_base_minor THEN
        RAISE EXCEPTION 'Verified amount does not match selected amount'
          USING ERRCODE = '22023';
      END IF;
      IF p_gross_amount_minor < v_base_minor THEN
        RAISE EXCEPTION 'Verified amount is below selected amount'
          USING ERRCODE = '22023';
      END IF;
      v_base_kes := v_existing.base_amount_kes;
      v_coins := v_existing.selected_coins;
      v_coin_to_ksh := v_existing.coin_to_ksh;
      v_rate_to_kes := 1;
      v_rate_id := NULL;
      v_fee_minor := p_gross_amount_minor - v_base_minor;

      UPDATE public.payment_transactions
      SET status = 'completed',
          amount_kes = v_base_kes,
          coins_credited = v_coins,
          charged_currency = v_currency,
          charged_amount_minor = p_gross_amount_minor,
          requested_amount_minor = v_base_minor,
          fee_amount_minor = v_fee_minor,
          exchange_rate_to_kes = v_rate_to_kes,
          updated_at = now(),
          metadata = COALESCE(metadata, '{}'::jsonb) || jsonb_build_object(
            'source', 'verify-coin-payment',
            'auth_user_id', p_user_id,
            'charged_currency', v_currency,
            'charged_amount_minor', p_gross_amount_minor,
            'gross_amount_minor', p_gross_amount_minor,
            'requested_amount_minor', v_base_minor,
            'fee_amount_minor', v_fee_minor,
            'paystack_fees_minor', p_fees_minor,
            'base_amount_kes', v_base_kes,
            'selected_coins', v_coins,
            'coins_credited', v_coins,
            'snapshot', true
          )
      WHERE id = v_existing.id;
    END IF;
  END IF;

  -- No snapshot credited above: legacy checkout initiated before the
  -- snapshot existed. Derive from requested_amount (base), not gross.
  IF v_coins IS NULL THEN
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
        'selected_coins', NULL,
        'balance', COALESCE(v_balance, 0),
        'base_amount_kes', NULL,
        'charged_currency', v_currency,
        'charged_amount_minor', p_gross_amount_minor,
        'gross_amount_minor', p_gross_amount_minor,
        'requested_amount_minor', p_requested_amount_minor,
        'fee_amount_minor', NULL
      );
    END IF;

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

    -- Base = requested_amount when Paystack reports it below gross
    -- (customer bore the fee on top); otherwise the gross itself.
    v_effective_minor := CASE
      WHEN p_requested_amount_minor IS NOT NULL
       AND p_requested_amount_minor < p_gross_amount_minor
      THEN p_requested_amount_minor
      ELSE p_gross_amount_minor
    END;
    v_fee_minor := p_gross_amount_minor - v_effective_minor;
    v_base_kes := round((v_effective_minor::numeric / 100) * v_rate_to_kes, 2);
    v_coins := round(v_base_kes / v_coin_to_ksh, 2);
    IF v_base_kes <= 0 OR v_coins <= 0 THEN
      RAISE EXCEPTION 'Payment amount is too small to credit coins' USING ERRCODE = '22023';
    END IF;

    IF v_existing.id IS NOT NULL THEN
      -- Pre-snapshot pending row: complete it in place.
      UPDATE public.payment_transactions
      SET status = 'completed',
          amount_kes = v_base_kes,
          base_amount_kes = v_base_kes,
          selected_coins = v_coins,
          coins_credited = v_coins,
          charged_currency = v_currency,
          charged_amount_minor = p_gross_amount_minor,
          requested_amount_minor = v_effective_minor,
          fee_amount_minor = v_fee_minor,
          exchange_rate_to_kes = v_rate_to_kes,
          exchange_rate_id = v_rate_id,
          coin_to_ksh = v_coin_to_ksh,
          purpose = 'coin_purchase',
          updated_at = now(),
          metadata = COALESCE(metadata, '{}'::jsonb) || jsonb_build_object(
            'source', 'verify-coin-payment',
            'auth_user_id', p_user_id,
            'charged_currency', v_currency,
            'charged_amount_minor', p_gross_amount_minor,
            'gross_amount_minor', p_gross_amount_minor,
            'requested_amount_minor', v_effective_minor,
            'fee_amount_minor', v_fee_minor,
            'paystack_fees_minor', p_fees_minor,
            'exchange_rate_to_kes', v_rate_to_kes,
            'coin_to_ksh', v_coin_to_ksh,
            'base_amount_kes', v_base_kes,
            'selected_coins', v_coins,
            'coins_credited', v_coins,
            'snapshot', false
          )
      WHERE id = v_existing.id;
    ELSE
      INSERT INTO public.payment_transactions (
        user_id, paystack_reference, amount_kes, coins_credited, status,
        charged_currency, charged_amount_minor, exchange_rate_to_kes,
        exchange_rate_id, coin_to_ksh, purpose, metadata,
        base_amount_kes, selected_coins, requested_amount_minor, fee_amount_minor
      ) VALUES (
        v_profile_id, v_ref, v_base_kes, v_coins, 'completed',
        v_currency, p_gross_amount_minor, v_rate_to_kes,
        v_rate_id, v_coin_to_ksh, 'coin_purchase',
        jsonb_build_object(
          'source', 'verify-coin-payment',
          'auth_user_id', p_user_id,
          'charged_currency', v_currency,
          'charged_amount_minor', p_gross_amount_minor,
          'gross_amount_minor', p_gross_amount_minor,
          'requested_amount_minor', v_effective_minor,
          'fee_amount_minor', v_fee_minor,
          'paystack_fees_minor', p_fees_minor,
          'exchange_rate_to_kes', v_rate_to_kes,
          'coin_to_ksh', v_coin_to_ksh,
          'base_amount_kes', v_base_kes,
          'selected_coins', v_coins,
          'coins_credited', v_coins,
          'snapshot', false
        ),
        v_base_kes, v_coins, v_effective_minor, v_fee_minor
      );
    END IF;
  END IF;

  INSERT INTO public.wallets (user_id, balance)
  VALUES (p_user_id, v_coins)
  ON CONFLICT (user_id)
  DO UPDATE SET balance = round((COALESCE(public.wallets.balance, 0) + v_coins)::numeric, 2),
                updated_at = now()
  RETURNING balance INTO v_balance;

  v_description := 'Coin top-up · ' || v_currency || ' ' ||
    to_char(COALESCE(v_base_minor, v_effective_minor, p_gross_amount_minor)::numeric / 100,
            'FM999999999990.00') ||
    ' (KES ' || to_char(v_base_kes, 'FM999999999990.00') || ')' ||
    CASE WHEN COALESCE(v_fee_minor, 0) > 0
         THEN ' + ' || v_currency || ' ' ||
              to_char(v_fee_minor::numeric / 100, 'FM999999999990.00') || ' fee'
         ELSE '' END;

  INSERT INTO public.coin_transactions (
    user_id, amount, transaction_type, paystack_reference, description
  ) VALUES (
    v_profile_id, v_coins, 'coin_purchase', v_ref, v_description
  );

  RETURN jsonb_build_object(
    'success', true,
    'deduplicated', false,
    'coins', v_coins,
    'selected_coins', v_coins,
    'balance', COALESCE(v_balance, 0),
    'base_amount_kes', v_base_kes,
    'charged_currency', v_currency,
    'charged_amount_minor', p_gross_amount_minor,
    'gross_amount_minor', p_gross_amount_minor,
    'requested_amount_minor', COALESCE(v_base_minor, v_effective_minor),
    'fee_amount_minor', v_fee_minor
  );
END;
$function$;

REVOKE ALL ON FUNCTION public.credit_verified_coin_payment_v3(uuid, text, text, bigint, bigint, bigint)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.credit_verified_coin_payment_v3(uuid, text, text, bigint, bigint, bigint)
  TO service_role;

-- Keep the v2 entry point for any not-yet-updated caller. It has no
-- requested_amount, so legacy no-snapshot payments still derive from
-- gross through this path, but snapshotted payments credit exactly the
-- selected coins.
CREATE OR REPLACE FUNCTION public.credit_verified_coin_payment_v2(
  p_user_id uuid,
  p_paystack_reference text,
  p_charged_currency text,
  p_charged_amount_minor bigint
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
BEGIN
  RETURN public.credit_verified_coin_payment_v3(
    p_user_id, p_paystack_reference, p_charged_currency,
    p_charged_amount_minor, NULL, NULL
  );
END;
$function$;

REVOKE ALL ON FUNCTION public.credit_verified_coin_payment_v2(uuid, text, text, bigint)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.credit_verified_coin_payment_v2(uuid, text, text, bigint)
  TO service_role;
