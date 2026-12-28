BEGIN;
ALTER TABLE public.creator_earnings_ledger ALTER COLUMN display_amount DROP NOT NULL;
ALTER TABLE public.creator_earnings_ledger DROP CONSTRAINT IF EXISTS creator_earnings_ledger_display_amount_check;
ALTER TABLE public.creator_earnings_ledger ADD CONSTRAINT creator_earnings_ledger_display_amount_check
  CHECK (display_amount IS NULL OR display_amount>0);

CREATE OR REPLACE FUNCTION public.bl_record_creator_earning(
  p_creator_id uuid,p_category text,p_source_type text,p_source_id text,
  p_original_amount numeric,p_original_currency text,p_usd_amount numeric
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_currency text; v_rate numeric; v_rate_id uuid; v_id uuid; v_display_amount numeric;
BEGIN
  IF COALESCE(auth.role(),'')<>'service_role' AND current_user NOT IN ('postgres','supabase_admin') THEN
    RAISE EXCEPTION 'Trusted server recording required' USING ERRCODE='42501';
  END IF;
  IF p_category NOT IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization')
     OR p_original_amount<=0 OR p_usd_amount<=0 OR NULLIF(trim(p_source_type),'') IS NULL
     OR NULLIF(trim(p_source_id),'') IS NULL THEN
    RAISE EXCEPTION 'Invalid earning transaction' USING ERRCODE='22023';
  END IF;
  SELECT COALESCE(w.display_currency_code,cc.currency_code,'USD') INTO v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=p.user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=p_creator_id OR p.id=p_creator_id
  ORDER BY CASE WHEN p.user_id=p_creator_id THEN 0 ELSE 1 END LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT r.id,r.configured_rate INTO v_rate_id,v_rate
  FROM public.bl_exchange_rates r JOIN public.bl_currency_catalog c
    ON c.currency_code=r.currency_code AND c.is_active
  WHERE r.currency_code=v_currency AND r.is_active AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NOT NULL THEN v_display_amount:=round(p_usd_amount*v_rate,8); END IF;
  INSERT INTO public.creator_earnings_ledger(creator_id,earning_category,source_type,source_transaction_id,
    original_amount,original_currency,usd_amount,display_currency_code,display_amount,exchange_rate_id)
  VALUES(p_creator_id,p_category,p_source_type,p_source_id,p_original_amount,upper(p_original_currency),
    p_usd_amount,v_currency,v_display_amount,v_rate_id)
  ON CONFLICT(source_type,source_transaction_id,earning_category) DO NOTHING
  RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) TO service_role;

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
  IF v_code IN ('USD','KES') AND p_is_active IS FALSE THEN
    RAISE EXCEPTION 'USD accounting reference and KES source conversion currency cannot be deactivated';
  END IF;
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
COMMIT;
