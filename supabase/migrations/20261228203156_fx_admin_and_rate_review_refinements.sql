BEGIN;

ALTER TABLE public.bl_withdrawal_country_settings
  ALTER COLUMN minimum_withdrawal DROP NOT NULL;
UPDATE public.bl_withdrawal_country_settings w
SET minimum_withdrawal=NULL
WHERE NOT EXISTS (
  SELECT 1 FROM public.bl_exchange_rates r
  WHERE r.currency_code=w.currency_code AND r.is_active AND r.effective_at<=now()
);

CREATE OR REPLACE FUNCTION public.admin_get_currency_configuration()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() THEN RAISE EXCEPTION 'Finance administrator privileges required' USING ERRCODE='42501'; END IF;
  RETURN jsonb_build_object(
    'currencies',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',c.currency_code,'symbol',c.symbol,'active',c.is_active,'rate_status',c.rate_status,
      'reference_rate',r.reference_rate,'configured_rate',r.configured_rate,'adjustment_percent',r.adjustment_percent,
      'effective_at',r.effective_at,'source',r.source,'reason',r.change_reason,'updated_by',r.created_by)
      ORDER BY c.currency_code),'[]'::jsonb)
      FROM public.bl_currency_catalog c LEFT JOIN LATERAL
      (SELECT * FROM public.bl_exchange_rates x WHERE x.currency_code=c.currency_code AND x.is_active AND x.effective_at<=now()
       ORDER BY effective_at DESC LIMIT 1) r ON true),
    'rate_history',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'id',h.id,'currency_code',h.currency_code,'reference_rate',h.reference_rate,
      'configured_rate',h.configured_rate,'adjustment_percent',h.adjustment_percent,
      'source',h.source,'effective_at',h.effective_at,'created_at',h.created_at,
      'created_by',h.created_by,'change_reason',h.change_reason,'active',h.is_active)
      ORDER BY h.effective_at DESC),'[]'::jsonb) FROM public.bl_exchange_rates h),
    'withdrawal_minimums',(SELECT COALESCE(jsonb_agg(to_jsonb(w) ORDER BY country_code),'[]'::jsonb)
      FROM public.bl_withdrawal_country_settings w),
    'rates_requiring_review',(SELECT count(*) FROM public.bl_currency_catalog c
      WHERE c.is_active AND c.rate_status='requires_review')
  );
END;
$$;
REVOKE ALL ON FUNCTION public.admin_get_currency_configuration() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_get_currency_configuration() TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_upsert_exchange_rate(
  p_currency_code text,p_reference_rate numeric,p_configured_rate numeric,p_source text,
  p_effective_at timestamptz,p_reason text,p_finance_confirmation boolean
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_id uuid; v_code text:=upper(trim(p_currency_code)); v_adjust numeric;
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF p_reference_rate<=0 OR p_configured_rate<=0 OR length(trim(COALESCE(p_reason,'')))<8
     OR NULLIF(trim(p_source),'') IS NULL THEN RAISE EXCEPTION 'Valid rates, source and change reason are required' USING ERRCODE='22023'; END IF;
  IF NOT EXISTS(SELECT 1 FROM public.bl_currency_catalog WHERE currency_code=v_code) THEN
    INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,is_active,rate_status)
    VALUES(v_code,v_code,v_code,true,'requires_review');
  END IF;
  v_adjust:=((p_configured_rate/p_reference_rate)-1)*100;
  INSERT INTO public.bl_exchange_rates(currency_code,reference_rate,configured_rate,adjustment_percent,
    source,effective_at,created_by,change_reason,is_active)
  VALUES(v_code,p_reference_rate,p_configured_rate,v_adjust,p_source,COALESCE(p_effective_at,now()),
    auth.uid(),trim(p_reason),true) RETURNING id INTO v_id;
  UPDATE public.bl_currency_catalog SET rate_status='active',updated_at=now() WHERE currency_code=v_code;
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.exchange_rate.updated','currency',1,
    'Exchange rate version created',jsonb_build_object('currency',v_code,'reference_rate',p_reference_rate,
    'configured_rate',p_configured_rate,'adjustment_percent',v_adjust,'effective_at',p_effective_at,'reason',p_reason));
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.admin_upsert_exchange_rate(text,numeric,numeric,text,timestamptz,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_upsert_exchange_rate(text,numeric,numeric,text,timestamptz,text,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_set_currency_status(
  p_currency_code text,p_is_active boolean,p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_code text:=upper(trim(p_currency_code));
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF v_code='USD' AND p_is_active IS FALSE THEN RAISE EXCEPTION 'USD accounting reference cannot be deactivated'; END IF;
  IF length(trim(COALESCE(p_reason,'')))<8 THEN RAISE EXCEPTION 'A change reason is required' USING ERRCODE='22023'; END IF;
  UPDATE public.bl_currency_catalog SET is_active=p_is_active,
    rate_status=CASE WHEN NOT p_is_active THEN 'inactive'
      WHEN EXISTS(SELECT 1 FROM public.bl_exchange_rates r WHERE r.currency_code=v_code AND r.is_active AND r.effective_at<=now()) THEN 'active'
      ELSE 'requires_review' END,updated_at=now()
  WHERE currency_code=v_code;
  IF NOT FOUND THEN RAISE EXCEPTION 'Unknown currency code'; END IF;
  IF NOT p_is_active THEN UPDATE public.bl_exchange_rates SET is_active=false WHERE currency_code=v_code; END IF;
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.status.updated','currency',1,'Currency activation changed',
    jsonb_build_object('currency',v_code,'active',p_is_active,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_set_currency_status(text,boolean,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_set_currency_status(text,boolean,text,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_add_supported_country(
  p_country_code text,p_currency_code text,p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_country text:=upper(trim(p_country_code));v_currency text:=upper(trim(p_currency_code));
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF v_country !~ '^[A-Z]{2}$' OR length(trim(COALESCE(p_reason,'')))<8
     OR NOT EXISTS(SELECT 1 FROM public.bl_currency_catalog WHERE currency_code=v_currency AND is_active) THEN
    RAISE EXCEPTION 'Valid country, active currency and reason are required' USING ERRCODE='22023';
  END IF;
  INSERT INTO public.bl_country_currency(country_code,currency_code,is_supported)
  VALUES(v_country,v_currency,true)
  ON CONFLICT(country_code) DO UPDATE SET currency_code=EXCLUDED.currency_code,is_supported=true;
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.country.added','country',1,'Supported payout country configured',
    jsonb_build_object('country',v_country,'currency',v_currency,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_add_supported_country(text,text,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_add_supported_country(text,text,text,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.creator_get_earnings_summary()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_uid uuid:=auth.uid(); v_country text; v_currency text:='USD'; v_symbol text:='$';
  v_rate numeric:=1; v_rate_id uuid; v_unlocked boolean:=false; v_minimum numeric;
  v_total numeric:=0; v_post numeric:=0; v_live numeric:=0; v_sub numeric:=0; v_song numeric:=0; v_content numeric:=0;
  v_pending numeric:=0; v_completed numeric:=0; v_withdrawable numeric:=0; v_locked numeric:=0;
  v_artist_claimed boolean:=false; v_entitlement jsonb:='{}'::jsonb;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT COALESCE(w.display_country_code,p.country_code),COALESCE(w.display_currency_code,cc.currency_code,'USD')
  INTO v_country,v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=p.user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=v_uid OR p.id=v_uid ORDER BY CASE WHEN p.user_id=v_uid THEN 0 ELSE 1 END LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT symbol INTO v_symbol FROM public.bl_currency_catalog WHERE currency_code=v_currency AND is_active;
  SELECT id,configured_rate INTO v_rate_id,v_rate FROM public.bl_exchange_rates r
  JOIN public.bl_currency_catalog c ON c.currency_code=r.currency_code AND c.is_active
  WHERE r.currency_code=v_currency AND r.is_active AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  v_unlocked:=public.creator_is_monetized(v_uid);
  SELECT EXISTS(SELECT 1 FROM public.profiles p WHERE p.user_id=v_uid AND NULLIF(p.apple_music_artist_id,'') IS NOT NULL)
  INTO v_artist_claimed;
  SELECT jsonb_build_object('pathway',e.pathway,'starts_at',e.starts_at,'unlocks_at',e.unlocks_at,
    'status',CASE WHEN e.status='revoked' THEN 'revoked' WHEN now()>=e.unlocks_at THEN 'unlocked' ELSE 'waiting' END)
  INTO v_entitlement FROM public.creator_monetization_entitlements e WHERE e.user_id=v_uid;
  SELECT
    COALESCE(SUM(usd_amount),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='post_video_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='livestream_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='creator_subscription'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='song_unlock'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='content_monetization'),0)
  INTO v_total,v_post,v_live,v_sub,v_song,v_content
  FROM public.creator_earnings_ledger WHERE creator_id=v_uid AND transaction_status='confirmed';
  SELECT COALESCE(SUM(amount_usd) FILTER(WHERE status IN ('pending','processing')),0),
    COALESCE(SUM(amount_usd) FILTER(WHERE status='completed'),0)
  INTO v_pending,v_completed FROM public.withdrawal_requests WHERE user_id=v_uid;
  v_locked:=CASE WHEN v_unlocked THEN 0 ELSE v_total END;
  v_withdrawable:=CASE WHEN v_unlocked THEN GREATEST(v_total-v_pending-v_completed,0) ELSE 0 END;
  IF v_rate IS NOT NULL THEN
    SELECT minimum_withdrawal INTO v_minimum FROM public.bl_withdrawal_country_settings WHERE country_code=v_country;
    IF NOT FOUND THEN v_minimum:=10*v_rate; END IF;
  END IF;
  RETURN jsonb_build_object(
    'currency_code',v_currency,'currency_symbol',COALESCE(v_symbol,v_currency),'country_code',v_country,
    'exchange_rate',v_rate,'exchange_rate_id',v_rate_id,'rate_available',v_rate IS NOT NULL,
    'minimum_withdrawal',v_minimum,
    'total_earned',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_total*v_rate,8) END,
    'locked_balance',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_locked*v_rate,8) END,
    'withdrawable_balance',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_withdrawable*v_rate,8) END,
    'pending_withdrawal',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_pending*v_rate,8) END,
    'completed_withdrawals',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_completed*v_rate,8) END,
    'post_video_gifts',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_post*v_rate,8) END,
    'livestream_gifts',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_live*v_rate,8) END,
    'creator_subscriptions',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_sub*v_rate,8) END,
    'song_unlocks',CASE WHEN v_artist_claimed AND v_rate IS NOT NULL THEN round(v_song*v_rate,8) ELSE NULL END,
    'content_monetization',CASE WHEN v_rate IS NULL THEN NULL ELSE round(v_content*v_rate,8) END,
    'artist_profile_claimed',v_artist_claimed,'monetization_unlocked',v_unlocked,
    'withdrawals_locked',NOT v_unlocked OR v_rate IS NULL,'entitlement',COALESCE(v_entitlement,'{}'::jsonb)
  );
END;
$$;
REVOKE ALL ON FUNCTION public.creator_get_earnings_summary() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_get_earnings_summary() TO authenticated;

CREATE OR REPLACE FUNCTION public.creator_request_withdrawal(
  p_amount_local numeric,p_payout_account_id uuid,p_idempotency_key uuid
)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_uid uuid:=auth.uid(); v_account public.creator_payout_accounts%ROWTYPE;
  v_summary jsonb; v_currency text; v_rate numeric; v_rate_id uuid; v_usd numeric;
  v_min numeric; v_available numeric; v_country text; v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_idempotency_key IS NULL OR p_amount_local<=0 THEN RAISE EXCEPTION 'Invalid withdrawal request' USING ERRCODE='22023'; END IF;
  IF EXISTS(SELECT 1 FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key) THEN
    RETURN (SELECT jsonb_build_object('success',true,'withdrawal_id',id,'status',status)
      FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key);
  END IF;
  IF NOT public.creator_is_monetized(v_uid) THEN
    RAISE EXCEPTION 'Your earnings are safely stored until you unlock your monetization after finishing your monetization criteria.' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_account FROM public.creator_payout_accounts
  WHERE id=p_payout_account_id AND user_id=v_uid AND verification_status='verified' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'A verified payout account is required' USING ERRCODE='42501'; END IF;
  v_summary:=public.creator_get_earnings_summary();
  IF COALESCE((v_summary->>'rate_available')::boolean,false) IS NOT TRUE THEN
    RAISE EXCEPTION 'Your display currency rate is awaiting finance review' USING ERRCODE='22023';
  END IF;
  v_currency:=v_summary->>'currency_code';v_country:=v_summary->>'country_code';
  v_rate:=(v_summary->>'exchange_rate')::numeric;v_rate_id:=(v_summary->>'exchange_rate_id')::uuid;
  IF v_currency<>v_account.currency_code OR v_account.country_code IS DISTINCT FROM v_country THEN
    RAISE EXCEPTION 'Payout country and currency must match your verified payout account' USING ERRCODE='22023';
  END IF;
  IF NOT EXISTS(SELECT 1 FROM public.bl_withdrawal_country_settings w
    WHERE w.country_code=v_country AND w.currency_code=v_currency AND w.payout_enabled IS TRUE) THEN
    RAISE EXCEPTION 'Payouts are not yet enabled for this verified country' USING ERRCODE='22023';
  END IF;
  v_usd:=p_amount_local/v_rate;
  v_min:=(v_summary->>'minimum_withdrawal')::numeric;
  v_available:=(v_summary->>'withdrawable_balance')::numeric;
  IF v_min IS NULL THEN RAISE EXCEPTION 'The minimum withdrawal is awaiting finance configuration' USING ERRCODE='22023'; END IF;
  IF p_amount_local<v_min THEN RAISE EXCEPTION 'Minimum withdrawal is % %',v_summary->>'currency_symbol',v_min USING ERRCODE='22023'; END IF;
  IF p_amount_local>v_available THEN RAISE EXCEPTION 'Insufficient withdrawable balance' USING ERRCODE='22023'; END IF;
  INSERT INTO public.withdrawal_requests(user_id,payout_account_id,amount_usd,amount_local,currency_code,exchange_rate_id,idempotency_key)
  VALUES(v_uid,p_payout_account_id,v_usd,p_amount_local,v_currency,v_rate_id,p_idempotency_key)
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'withdrawal_id',v_id,'status','pending');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_request_withdrawal(numeric,uuid,uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_request_withdrawal(numeric,uuid,uuid) TO authenticated;

COMMIT;
