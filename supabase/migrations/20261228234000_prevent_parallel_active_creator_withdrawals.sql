BEGIN;
CREATE OR REPLACE FUNCTION public.creator_request_withdrawal(p_amount_local numeric, p_payout_account_id uuid, p_idempotency_key uuid)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO ''
AS $function$
DECLARE
  v_uid uuid:=auth.uid();
  v_account public.creator_payout_accounts%ROWTYPE;
  v_currency text; v_rate numeric; v_rate_id uuid; v_usd numeric;
  v_min numeric; v_available_usd numeric; v_pending_usd numeric; v_completed_usd numeric;
  v_id uuid; v_hold boolean:=true; v_existing_status text;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_idempotency_key IS NULL OR p_amount_local<=0 THEN RAISE EXCEPTION 'Invalid withdrawal request' USING ERRCODE='22023'; END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended(v_uid::text,0));
  IF EXISTS(SELECT 1 FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key) THEN
    RETURN (SELECT jsonb_build_object('success',true,'withdrawal_id',id,'status',status)
      FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key);
  END IF;
  SELECT id,status INTO v_id,v_existing_status FROM public.withdrawal_requests
  WHERE user_id=v_uid AND status IN ('pending','processing')
  ORDER BY created_at LIMIT 1;
  IF FOUND THEN
    RETURN jsonb_build_object('success',true,'withdrawal_id',v_id,'status',v_existing_status,'existing_request',true);
  END IF;
  SELECT universal_withdrawal_lock INTO v_hold FROM public.bl_financial_policy WHERE singleton=true;
  IF COALESCE(v_hold,true) AND NOT public.creator_is_monetized(v_uid) THEN
    RAISE EXCEPTION 'Your earnings are safely stored until you unlock your monetization after finishing your monetization criteria.' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_account FROM public.creator_payout_accounts
  WHERE id=p_payout_account_id AND user_id=v_uid AND verification_status='verified' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'A verified payout account is required' USING ERRCODE='42501'; END IF;
  v_currency:=v_account.currency_code;
  SELECT r.id,r.configured_rate INTO v_rate_id,v_rate
  FROM public.bl_exchange_rates r JOIN public.bl_currency_catalog c
    ON c.currency_code=r.currency_code AND c.is_active
  WHERE r.currency_code=v_currency AND r.is_active AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NULL THEN RAISE EXCEPTION 'The verified payout currency rate is awaiting finance review' USING ERRCODE='22023'; END IF;
  SELECT minimum_withdrawal INTO v_min
  FROM public.bl_withdrawal_country_settings
  WHERE country_code=v_account.country_code AND currency_code=v_currency AND payout_enabled IS TRUE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Payouts are not enabled for your verified payout country' USING ERRCODE='22023'; END IF;
  IF v_min IS NULL THEN RAISE EXCEPTION 'The minimum withdrawal for your verified payout country is awaiting finance configuration' USING ERRCODE='22023'; END IF;
  IF p_amount_local<v_min THEN RAISE EXCEPTION 'Minimum withdrawal is % %',v_currency,v_min USING ERRCODE='22023'; END IF;
  SELECT
    COALESCE((SELECT SUM(l.usd_amount) FROM public.creator_earnings_ledger l
      WHERE l.creator_id=v_uid AND l.transaction_status='confirmed'),0),
    COALESCE((SELECT SUM(w.amount_usd) FROM public.withdrawal_requests w
      WHERE w.user_id=v_uid AND w.status IN ('pending','processing')),0),
    COALESCE((SELECT SUM(w.amount_usd) FROM public.withdrawal_requests w
      WHERE w.user_id=v_uid AND w.status='completed'),0)
  INTO v_available_usd,v_pending_usd,v_completed_usd;
  v_available_usd:=GREATEST(v_available_usd-v_pending_usd-v_completed_usd,0);
  IF p_amount_local/v_rate>v_available_usd THEN RAISE EXCEPTION 'Insufficient withdrawable balance' USING ERRCODE='22023'; END IF;
  v_usd:=p_amount_local/v_rate;
  INSERT INTO public.withdrawal_requests(user_id,payout_account_id,amount_usd,amount_local,currency_code,exchange_rate_id,idempotency_key)
  VALUES(v_uid,p_payout_account_id,v_usd,p_amount_local,v_currency,v_rate_id,p_idempotency_key)
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'withdrawal_id',v_id,'status','pending');
END;
$function$
;
COMMIT;
