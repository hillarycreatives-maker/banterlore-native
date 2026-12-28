BEGIN;

-- Source earning tables use profiles.id, while the immutable ledger is keyed by auth.users.id.
-- Resolve both forms before recording, and require an actual claimed Artist Center profile for song income.
CREATE OR REPLACE FUNCTION public.bl_record_creator_earning(
  p_creator_id uuid,p_category text,p_source_type text,p_source_id text,
  p_original_amount numeric,p_original_currency text,p_usd_amount numeric
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_creator_user_id uuid;
  v_currency text;
  v_rate numeric;
  v_rate_id uuid;
  v_id uuid;
  v_display_amount numeric;
  v_is_artist boolean:=false;
  v_artist_id text;
BEGIN
  IF COALESCE(auth.role(),'')<>'service_role' AND current_user NOT IN ('postgres','supabase_admin') THEN
    RAISE EXCEPTION 'Trusted server recording required' USING ERRCODE='42501';
  END IF;
  IF p_category NOT IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization')
     OR p_original_amount<=0 OR p_usd_amount<=0 OR NULLIF(trim(p_source_type),'') IS NULL
     OR NULLIF(trim(p_source_id),'') IS NULL THEN
    RAISE EXCEPTION 'Invalid earning transaction' USING ERRCODE='22023';
  END IF;

  SELECT p.user_id,p.is_artist,p.apple_music_artist_id
    INTO v_creator_user_id,v_is_artist,v_artist_id
  FROM public.profiles p
  WHERE p.user_id=p_creator_id OR p.id=p_creator_id
  ORDER BY CASE WHEN p.user_id=p_creator_id THEN 0 ELSE 1 END
  LIMIT 1;

  IF v_creator_user_id IS NULL THEN
    RAISE EXCEPTION 'Creator profile could not be resolved to an authenticated account' USING ERRCODE='23503';
  END IF;

  IF p_category='song_unlock' AND (v_is_artist IS NOT TRUE OR NULLIF(trim(v_artist_id),'') IS NULL) THEN
    RETURN NULL;
  END IF;

  SELECT COALESCE(w.display_currency_code,cc.currency_code,'USD') INTO v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=v_creator_user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=v_creator_user_id
  LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');

  SELECT r.id,r.configured_rate INTO v_rate_id,v_rate
  FROM public.bl_exchange_rates r
  JOIN public.bl_currency_catalog c ON c.currency_code=r.currency_code AND c.is_active
  WHERE r.currency_code=v_currency AND r.is_active AND r.effective_at<=now()
  ORDER BY r.effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NOT NULL THEN v_display_amount:=round(p_usd_amount*v_rate,8); END IF;

  INSERT INTO public.creator_earnings_ledger(
    creator_id,earning_category,source_type,source_transaction_id,
    original_amount,original_currency,usd_amount,display_currency_code,display_amount,exchange_rate_id
  )
  VALUES(
    v_creator_user_id,p_category,p_source_type,p_source_id,
    p_original_amount,upper(p_original_currency),p_usd_amount,v_currency,v_display_amount,v_rate_id
  )
  ON CONFLICT(source_type,source_transaction_id,earning_category) DO NOTHING
  RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;

-- A paid permanent order may be recorded before identity approval. Re-evaluate entitlement
-- when identity review is completed, and when the permanent badge itself is granted.
CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_identity()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.requested_plan='permanent' THEN
    PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id);
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_identity ON public.badge_identity_applications;
CREATE TRIGGER bl_sync_permanent_entitlement_identity
AFTER INSERT OR UPDATE OF status,payment_name_match,payment_identity_verified_by_admin,reviewed_at
ON public.badge_identity_applications
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_identity();

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_badge()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.entitlement_type='permanent' THEN
    PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id);
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_badge ON public.verification_badges;
CREATE TRIGGER bl_sync_permanent_entitlement_badge
AFTER INSERT OR UPDATE OF entitlement_type,purchase_order_id,granted_at
ON public.verification_badges
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_badge();

COMMIT;
