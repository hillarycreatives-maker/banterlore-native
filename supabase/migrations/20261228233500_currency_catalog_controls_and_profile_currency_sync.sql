BEGIN;

CREATE OR REPLACE FUNCTION public.creator_get_earnings_summary()
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO ''
AS $function$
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
  SELECT EXISTS(SELECT 1 FROM public.profiles p WHERE p.user_id=v_uid AND p.is_artist IS TRUE AND NULLIF(p.apple_music_artist_id,'') IS NOT NULL)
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
$function$


CREATE OR REPLACE FUNCTION public.admin_get_currency_configuration()
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO ''
AS $function$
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
    'conversion_activity',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',a.display_currency_code,'transaction_count',a.transaction_count,
      'last_conversion_at',a.last_conversion_at)),'[]'::jsonb)
      FROM (SELECT display_currency_code,count(*)::bigint transaction_count,max(created_at) last_conversion_at
        FROM public.creator_earnings_ledger GROUP BY display_currency_code) a),
    'withdrawal_activity',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',a.currency_code,'request_count',a.request_count,'pending_amount',a.pending_amount,
      'last_request_at',a.last_request_at)),'[]'::jsonb)
      FROM (SELECT currency_code,count(*)::bigint request_count,
        COALESCE(sum(amount_local) FILTER(WHERE status IN ('pending','processing')),0) pending_amount,
        max(created_at) last_request_at FROM public.withdrawal_requests GROUP BY currency_code) a),
    'rates_requiring_review',(SELECT count(*) FROM public.bl_currency_catalog c
      WHERE c.is_active AND c.rate_status='requires_review'),
    'country_mappings',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'country_code',cc.country_code,'currency_code',cc.currency_code,'supported',cc.is_supported,
      'minimum_withdrawal',ws.minimum_withdrawal,'payout_enabled',ws.payout_enabled)
      ORDER BY cc.country_code),'[]'::jsonb)
      FROM public.bl_country_currency cc LEFT JOIN public.bl_withdrawal_country_settings ws
      ON ws.country_code=cc.country_code),
    'financial_policy',(SELECT to_jsonb(fp) FROM public.bl_financial_policy fp WHERE singleton=true),
    'supported_payout_countries',(SELECT count(*) FROM public.bl_withdrawal_country_settings WHERE payout_enabled)
  );
END;
$function$


CREATE OR REPLACE FUNCTION public.admin_add_supported_currency(
  p_currency_code text,p_currency_name text,p_symbol text,p_minor_units smallint,
  p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_code text:=upper(trim(p_currency_code));
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF v_code !~ '^[A-Z]{3}$' OR length(trim(COALESCE(p_currency_name,'')))<2
     OR length(trim(COALESCE(p_symbol,'')))<1 OR p_minor_units NOT BETWEEN 0 AND 4
     OR length(trim(COALESCE(p_reason,'')))<8 THEN
    RAISE EXCEPTION 'Valid ISO code, name, symbol, precision and reason are required' USING ERRCODE='22023';
  END IF;
  INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,minor_units,is_active,rate_status)
  VALUES(v_code,trim(p_currency_name),trim(p_symbol),p_minor_units,true,'requires_review')
  ON CONFLICT(currency_code) DO UPDATE SET
    currency_name=EXCLUDED.currency_name,symbol=EXCLUDED.symbol,minor_units=EXCLUDED.minor_units,
    updated_at=now();
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.catalog.added','currency',1,
    'Supported currency added or updated',jsonb_build_object(
      'currency',v_code,'name',p_currency_name,'symbol',p_symbol,'minor_units',p_minor_units,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_add_supported_currency(text,text,text,smallint,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_add_supported_currency(text,text,text,smallint,text,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.bl_sync_wallet_display_country()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_currency text;
BEGIN
  IF NEW.user_id IS NULL OR NEW.country_code IS NOT DISTINCT FROM OLD.country_code THEN RETURN NEW; END IF;
  SELECT currency_code INTO v_currency FROM public.bl_country_currency
  WHERE country_code=upper(trim(NEW.country_code)) AND is_supported=true;
  INSERT INTO public.creator_wallet_preferences(user_id,display_country_code,display_currency_code)
  VALUES(NEW.user_id,upper(trim(NEW.country_code)),COALESCE(v_currency,'USD'))
  ON CONFLICT(user_id) DO UPDATE SET
    display_country_code=EXCLUDED.display_country_code,
    display_currency_code=EXCLUDED.display_currency_code,
    updated_at=now();
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_wallet_display_country ON public.profiles;
CREATE TRIGGER bl_sync_wallet_display_country
AFTER UPDATE OF country_code ON public.profiles
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_wallet_display_country();

COMMIT;
