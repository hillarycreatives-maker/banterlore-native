BEGIN;
CREATE TABLE IF NOT EXISTS public.badge_subscription_secrets(
  subscription_id uuid PRIMARY KEY REFERENCES public.badge_subscriptions(id) ON DELETE CASCADE,
  paystack_email_token text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.badge_subscription_secrets ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.badge_subscription_secrets FROM PUBLIC,anon,authenticated;
GRANT SELECT,INSERT,UPDATE,DELETE ON public.badge_subscription_secrets TO service_role;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text,p_renewal_channel text DEFAULT 'card')
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_uid uuid:=auth.uid();v_dob date;v_order uuid;v_count integer;v_price numeric(12,2);v_enabled boolean;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_plan NOT IN ('permanent','monthly') OR p_renewal_channel NOT IN ('card','mpesa_manual') THEN RAISE EXCEPTION 'Invalid badge plan or payment channel'; END IF;
  SELECT date_of_birth INTO v_dob FROM public.profiles WHERE user_id=v_uid;
  IF v_dob IS NULL OR v_dob>(current_date-interval '18 years')::date THEN RETURN jsonb_build_object('success',false,'error','Verification badge purchases are available only to people aged 18 or older. Add and verify your date of birth first.'); END IF;
  IF EXISTS(SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active.'); END IF;
  IF p_plan='permanent' THEN
    SELECT permanent_price_kes INTO v_price FROM public.badge_pricing_settings WHERE id=true;
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders WHERE plan='permanent' AND (status IN ('paid_pending_identity','active') OR (status IN ('pending','initialized') AND reserved_until>now()));
    IF v_count>=500 THEN RETURN jsonb_build_object('success',false,'error','All 500 permanent verification badges have been sold or reserved.'); END IF;
    IF EXISTS(SELECT 1 FROM public.badge_purchase_orders WHERE user_id=v_uid AND plan='permanent' AND status IN ('pending','initialized','paid_pending_identity','active') AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))) THEN RETURN jsonb_build_object('success',false,'error','You already have a permanent badge checkout in progress.'); END IF;
  ELSE
    SELECT monthly_price_kes,monthly_enabled INTO v_price,v_enabled FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_enabled,false) OR v_price IS NULL THEN RETURN jsonb_build_object('success',false,'error','Monthly verification pricing has not yet been configured by BanterLore.'); END IF;
    IF p_renewal_channel='card' AND NOT EXISTS(SELECT 1 FROM public.badge_pricing_settings WHERE id=true AND NULLIF(paystack_plan_code,'') IS NOT NULL) THEN RETURN jsonb_build_object('success',false,'error','Monthly card renewal plan is not configured yet.'); END IF;
    IF EXISTS(SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status IN ('pending','past_due')) THEN RETURN jsonb_build_object('success',false,'error','Your monthly verification payment needs attention before another renewal.'); END IF;
    IF EXISTS(SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND current_period_end>now()
      AND (renewal_channel='card' OR current_period_end>now()+interval '5 days')) THEN
      RETURN jsonb_build_object('success',false,'error','Your monthly verification is already active. M-Pesa renewal becomes available during the final five days of the current period.');
    END IF;
  END IF;
  INSERT INTO public.badge_purchase_orders(user_id,plan,amount_kes,currency,status,reserved_until,renewal_channel)
  VALUES(v_uid,p_plan,v_price,'KES','pending',now()+interval '30 minutes',p_renewal_channel)
  RETURNING id INTO v_order;
  RETURN jsonb_build_object('success',true,'order_id',v_order,'plan',p_plan,'amount_kes',v_price,'currency','KES','renewal_channel',p_renewal_channel);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text,text) TO authenticated;
COMMIT;