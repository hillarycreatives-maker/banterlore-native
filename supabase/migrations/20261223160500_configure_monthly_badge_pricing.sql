BEGIN;
CREATE TABLE IF NOT EXISTS public.badge_pricing_settings (
  id boolean PRIMARY KEY DEFAULT true CHECK (id),
  permanent_price_kes numeric(12,2) NOT NULL DEFAULT 500 CHECK (permanent_price_kes = 500),
  monthly_price_kes numeric(12,2) CHECK (monthly_price_kes IS NULL OR monthly_price_kes > 0),
  monthly_enabled boolean NOT NULL DEFAULT false,
  updated_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.badge_pricing_settings(id) VALUES(true) ON CONFLICT(id) DO NOTHING;
ALTER TABLE public.badge_pricing_settings ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS badge_pricing_public_read ON public.badge_pricing_settings;
CREATE POLICY badge_pricing_public_read ON public.badge_pricing_settings FOR SELECT TO anon, authenticated USING(true);
DROP POLICY IF EXISTS badge_pricing_admin_update ON public.badge_pricing_settings;
CREATE POLICY badge_pricing_admin_update ON public.badge_pricing_settings FOR UPDATE TO authenticated USING(public.is_platform_admin()) WITH CHECK(public.is_platform_admin());
GRANT SELECT ON public.badge_pricing_settings TO anon, authenticated;
GRANT UPDATE ON public.badge_pricing_settings TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_dob date;
  v_order uuid;
  v_count integer;
  v_price numeric(12,2);
  v_monthly_enabled boolean;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_plan NOT IN ('permanent','monthly') THEN RAISE EXCEPTION 'Invalid badge plan'; END IF;
  SELECT date_of_birth INTO v_dob FROM public.profiles WHERE user_id=v_uid;
  IF v_dob IS NULL OR v_dob > (current_date - interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification badge purchases are available only to people aged 18 or older. Add and verify your date of birth first.');
  END IF;
  IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active.');
  END IF;
  SELECT permanent_price_kes,monthly_price_kes,monthly_enabled
  INTO v_price,v_price,v_monthly_enabled
  FROM public.badge_pricing_settings WHERE id=true;
  IF p_plan='permanent' THEN
    SELECT permanent_price_kes INTO v_price FROM public.badge_pricing_settings WHERE id=true;
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND status IN ('paid_pending_identity','active');
    IF v_count >= 500 THEN RETURN jsonb_build_object('success',false,'error','All 500 permanent verification badges have been sold.'); END IF;
    IF EXISTS (SELECT 1 FROM public.badge_purchase_orders WHERE user_id=v_uid AND plan='permanent' AND status IN ('pending','initialized','paid_pending_identity','active') AND reserved_until>now()) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge checkout in progress.');
    END IF;
  ELSE
    SELECT monthly_price_kes,monthly_enabled INTO v_price,v_monthly_enabled FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_monthly_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Monthly verification pricing has not yet been configured by BanterLore.');
    END IF;
    IF EXISTS (SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status IN ('pending','active','past_due')) THEN
      RETURN jsonb_build_object('success',false,'error','You already have an active or pending monthly badge subscription.');
    END IF;
  END IF;
  INSERT INTO public.badge_purchase_orders(user_id,plan,amount_kes,currency,status,reserved_until)
  VALUES(v_uid,p_plan,v_price,'KES','pending',now()+interval '30 minutes')
  RETURNING id INTO v_order;
  RETURN jsonb_build_object('success',true,'order_id',v_order,'plan',p_plan,'amount_kes',v_price,'currency','KES');
END;
$$;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text) TO authenticated;
COMMIT;