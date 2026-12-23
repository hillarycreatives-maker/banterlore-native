BEGIN;

ALTER TABLE public.badge_purchase_orders
  DROP CONSTRAINT IF EXISTS badge_purchase_orders_status_check;
ALTER TABLE public.badge_purchase_orders
  ADD CONSTRAINT badge_purchase_orders_status_check
  CHECK (status IN ('pending','initialized','paid_pending_identity','active','failed','cancelled','refunded','expired','refund_pending','refund_failed'));

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(
  p_plan text,
  p_renewal_channel text DEFAULT 'card'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_dob date;
  v_order uuid;
  v_count integer;
  v_price numeric(12,2);
  v_enabled boolean;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_plan NOT IN ('permanent','monthly') OR p_renewal_channel NOT IN ('card','mpesa_manual') THEN
    RAISE EXCEPTION 'Invalid badge plan or payment channel';
  END IF;
  SELECT date_of_birth INTO v_dob FROM public.profiles WHERE user_id=v_uid;
  IF v_dob IS NULL OR v_dob>(current_date-interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification badge purchases are available only to people aged 18 or older. Add and verify your date of birth first.');
  END IF;
  IF EXISTS(SELECT 1 FROM public.badge_purchase_orders WHERE user_id=v_uid AND status IN ('refund_pending','refund_failed')) THEN
    RETURN jsonb_build_object('success',false,'error','A previous badge refund needs to finish or be resolved by BanterLore support before another purchase.');
  END IF;
  IF EXISTS(SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active.');
  END IF;

  IF p_plan='permanent' THEN
    IF EXISTS(
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND (
        status IN ('pending','past_due')
        OR (status IN ('active','cancelled') AND current_period_end>now())
      )
    ) OR EXISTS(
      SELECT 1 FROM public.verification_badges
      WHERE user_id=v_uid AND entitlement_type='monthly' AND expires_at>now()
    ) THEN
      RETURN jsonb_build_object('success',false,'error','Your monthly verification is still active or needs payment attention. Cancel card auto-renewal if applicable and wait until the paid period ends before purchasing permanent verification.');
    END IF;
    SELECT permanent_price_kes INTO v_price FROM public.badge_pricing_settings WHERE id=true;
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active')
      OR (status IN ('pending','initialized') AND reserved_until>now())
    );
    IF v_count>=500 THEN
      RETURN jsonb_build_object('success',false,'error','All 500 permanent verification badges have been sold or reserved.');
    END IF;
    IF EXISTS(
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='permanent'
        AND status IN ('pending','initialized','paid_pending_identity','active')
        AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))
    ) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge checkout in progress.');
    END IF;
  ELSE
    SELECT monthly_price_kes,monthly_enabled INTO v_price,v_enabled
    FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Monthly verification pricing has not yet been configured by BanterLore.');
    END IF;
    IF p_renewal_channel='card' AND NOT EXISTS(
      SELECT 1 FROM public.badge_pricing_settings WHERE id=true AND NULLIF(paystack_plan_code,'') IS NOT NULL
    ) THEN
      RETURN jsonb_build_object('success',false,'error','Monthly card renewal plan is not configured yet.');
    END IF;
    IF EXISTS(
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('pending','past_due')
    ) THEN
      RETURN jsonb_build_object('success',false,'error','Your monthly verification payment needs attention before another renewal.');
    END IF;
    IF EXISTS(
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('active','cancelled')
        AND current_period_end>now()
        AND (
          (renewal_channel='card' AND NOT cancel_at_period_end)
          OR current_period_end>now()+interval '5 days'
        )
    ) THEN
      RETURN jsonb_build_object('success',false,'error','Your monthly verification is already active. M-Pesa renewal becomes available during the final five days of the current period.');
    END IF;
  END IF;

  INSERT INTO public.badge_purchase_orders(user_id,plan,amount_kes,currency,status,reserved_until,renewal_channel)
  VALUES(v_uid,p_plan,v_price,'KES','pending',now()+interval '30 minutes',p_renewal_channel)
  RETURNING id INTO v_order;
  RETURN jsonb_build_object(
    'success',true,'order_id',v_order,'plan',p_plan,'amount_kes',v_price,
    'currency','KES','renewal_channel',p_renewal_channel
  );
END;
$$;

REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text,text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text,text) TO authenticated;

COMMIT;