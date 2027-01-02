-- Rollback-only checks for 20270102130000_coin_payment_base_snapshot.sql.
-- Everything runs inside a DO block that raises TEST_ROLLBACK at the end,
-- so no rows/balances persist. Run against a DB where the migration is
-- applied, as postgres/service_role. Replace the two ids with a real
-- auth user id + profile id pair for that environment.
DO $$
DECLARE
  v_auth uuid := '47deb6a9-5c59-4988-aa3b-371ec11fa952';
  v_snap jsonb;
  v_credit jsonb;
  v_replay jsonb;
  v_balance_before numeric;
  v_balance_after numeric;
BEGIN
  SELECT COALESCE(balance, 0) INTO v_balance_before
  FROM public.wallets WHERE user_id = v_auth;

  -- 1. Snapshot: KES 10 selected at coin_to_ksh 0.5 -> 20 selected coins.
  v_snap := public.create_coin_payment_snapshot(
    v_auth, 'BL_COINS_TEST_SNAPSHOT_FEE', 10);
  IF (v_snap->>'selected_coins')::numeric <> 20 THEN
    RAISE EXCEPTION 'snapshot selected_coins expected 20 got %', v_snap;
  END IF;

  -- 2. Verify: gross KES 11 (base 10 + fee 1) credits exactly 20.
  v_credit := public.credit_verified_coin_payment_v3(
    v_auth, 'BL_COINS_TEST_SNAPSHOT_FEE', 'KES', 1100, 1000, 100);
  IF (v_credit->>'coins')::numeric <> 20
     OR (v_credit->>'base_amount_kes')::numeric <> 10
     OR (v_credit->>'fee_amount_minor')::bigint <> 100
     OR (v_credit->>'deduplicated')::boolean THEN
    RAISE EXCEPTION 'snapshot credit wrong: %', v_credit;
  END IF;

  -- 3. Replay same reference: deduplicated, no second credit.
  v_replay := public.credit_verified_coin_payment_v3(
    v_auth, 'BL_COINS_TEST_SNAPSHOT_FEE', 'KES', 1100, 1000, 100);
  IF NOT (v_replay->>'deduplicated')::boolean
     OR (v_replay->>'coins')::numeric <> 20 THEN
    RAISE EXCEPTION 'replay wrong: %', v_replay;
  END IF;

  -- 4. Legacy no-snapshot: requested_amount (base) beats gross.
  v_credit := public.credit_verified_coin_payment_v3(
    v_auth, 'BL_COINS_TEST_LEGACY_FEE', 'KES', 1100, 1000, 100);
  IF (v_credit->>'coins')::numeric <> 20 THEN
    RAISE EXCEPTION 'legacy credit wrong: %', v_credit;
  END IF;

  -- 5. v2 wrapper still credits the snapshot, not gross.
  PERFORM public.create_coin_payment_snapshot(
    v_auth, 'BL_COINS_TEST_V2_SNAPSHOT', 10);
  v_credit := public.credit_verified_coin_payment_v2(
    v_auth, 'BL_COINS_TEST_V2_SNAPSHOT', 'KES', 1100);
  IF (v_credit->>'coins')::numeric <> 20 THEN
    RAISE EXCEPTION 'v2 wrapper credit wrong: %', v_credit;
  END IF;

  SELECT COALESCE(balance, 0) INTO v_balance_after
  FROM public.wallets WHERE user_id = v_auth;
  IF v_balance_after - COALESCE(v_balance_before, 0) <> 60 THEN
    RAISE EXCEPTION 'balance delta expected 60 (20x3, replay excluded) got %',
      v_balance_after - COALESCE(v_balance_before, 0);
  END IF;

  RAISE EXCEPTION 'TEST_ROLLBACK';
EXCEPTION WHEN raise_exception THEN
  IF SQLERRM <> 'TEST_ROLLBACK' THEN RAISE; END IF;
END $$;
