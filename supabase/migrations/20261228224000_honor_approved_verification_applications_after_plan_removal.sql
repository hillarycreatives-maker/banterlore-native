BEGIN;

CREATE OR REPLACE FUNCTION public.prevent_disabling_badge_plan_with_open_identity_applications()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF OLD.permanent_enabled AND NOT NEW.permanent_enabled AND EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.requested_plan='permanent' AND a.status IN ('pending','under_review')
  ) THEN
    RAISE EXCEPTION 'Resolve pending permanent identity applications before disabling the plan; approved applications remain eligible to complete purchase';
  END IF;
  IF OLD.monthly_enabled AND NOT NEW.monthly_enabled AND EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.requested_plan='monthly' AND a.status IN ('pending','under_review')
  ) THEN
    RAISE EXCEPTION 'Resolve pending monthly identity applications before disabling the plan; approved applications remain eligible to complete purchase';
  END IF;
  RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.badge_admin_configure_plans(
  p_permanent_price_kes numeric,
  p_permanent_enabled boolean,
  p_permanent_inventory_limit integer,
  p_monthly_price_kes numeric,
  p_monthly_enabled boolean
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_reserved integer;v_sold integer;v_old_monthly_price numeric;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  IF p_permanent_price_kes IS NULL OR p_permanent_price_kes<=0 OR p_permanent_price_kes>100000 THEN
    RAISE EXCEPTION 'Permanent badge price must be between KSh 1 and KSh 100,000';
  END IF;
  IF p_permanent_inventory_limit IS NULL OR p_permanent_inventory_limit<1 OR p_permanent_inventory_limit>1000000 THEN
    RAISE EXCEPTION 'Permanent badge inventory limit must be between 1 and 1,000,000';
  END IF;
  IF p_monthly_price_kes IS NOT NULL AND (p_monthly_price_kes<=0 OR p_monthly_price_kes>100000) THEN
    RAISE EXCEPTION 'Monthly badge price must be between KSh 1 and KSh 100,000';
  END IF;
  IF p_monthly_enabled AND p_monthly_price_kes IS NULL THEN
    RAISE EXCEPTION 'Set a monthly badge price before enabling the plan';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
  SELECT count(*) FILTER (WHERE status IN ('paid_pending_identity','active')),
         count(*) FILTER (WHERE status IN ('pending','initialized') AND reserved_until>now())
  INTO v_sold,v_reserved FROM public.badge_purchase_orders WHERE plan='permanent';
  IF p_permanent_inventory_limit<COALESCE(v_sold,0)+COALESCE(v_reserved,0) THEN
    RAISE EXCEPTION 'Inventory limit cannot be lower than sold plus currently reserved badges';
  END IF;
  SELECT monthly_price_kes INTO v_old_monthly_price FROM public.badge_pricing_settings WHERE id=true;
  UPDATE public.badge_pricing_settings
  SET permanent_price_kes=round(p_permanent_price_kes,2),
      permanent_enabled=p_permanent_enabled,
      permanent_inventory_limit=p_permanent_inventory_limit,
      monthly_price_kes=COALESCE(round(p_monthly_price_kes,2),monthly_price_kes),
      monthly_enabled=p_monthly_enabled,
      paystack_plan_code=CASE
        WHEN p_monthly_price_kes IS NOT NULL AND v_old_monthly_price IS DISTINCT FROM round(p_monthly_price_kes,2)
          THEN NULL ELSE paystack_plan_code END,
      updated_by=auth.uid(),updated_at=now()
  WHERE id=true;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
  VALUES(auth.uid(),'verification_plans_configured','badge_pricing_settings',
    jsonb_build_object('permanent_price_kes',p_permanent_price_kes,
      'permanent_enabled',p_permanent_enabled,'permanent_inventory_limit',p_permanent_inventory_limit,
      'sold',v_sold,'reserved',v_reserved,'monthly_price_kes',COALESCE(p_monthly_price_kes,v_old_monthly_price),
      'monthly_enabled',p_monthly_enabled,'paystack_plan_reset',
      p_monthly_price_kes IS NOT NULL AND v_old_monthly_price IS DISTINCT FROM round(p_monthly_price_kes,2)));
  RETURN jsonb_build_object('success',true,'permanent_sold',v_sold,'permanent_reserved',v_reserved,
    'permanent_remaining',GREATEST(0,p_permanent_inventory_limit-v_sold-v_reserved));
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_configure_plans(numeric,boolean,integer,numeric,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_configure_plans(numeric,boolean,integer,numeric,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(
  p_plan text,p_renewal_channel text DEFAULT 'card'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_dob date;
  v_order uuid;
  v_price numeric(12,2);
  v_inventory_limit integer;
  v_count integer;
  v_app public.badge_identity_applications%ROWTYPE;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_plan NOT IN ('permanent','monthly') OR p_renewal_channel NOT IN ('card','mpesa_manual') THEN
    RAISE EXCEPTION 'Invalid verification plan or payment channel';
  END IF;
  IF p_plan='permanent' AND p_renewal_channel<>'card' THEN
    RAISE EXCEPTION 'Permanent verification is a one-time payment';
  END IF;
  SELECT date_of_birth INTO v_dob FROM public.profiles WHERE user_id=v_uid;
  IF v_dob IS NULL OR v_dob>(current_date-interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification is available only to people aged 18 or older');
  END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications
  WHERE user_id=v_uid AND status='approved' AND requested_plan=p_plan
  ORDER BY reviewed_at DESC NULLS LAST,submitted_at DESC LIMIT 1;
  IF NOT FOUND THEN
    RETURN jsonb_build_object('success',false,'error','Submit your identity documents and wait for administrator approval before purchasing a badge');
  END IF;
  IF lower((SELECT username FROM public.profiles WHERE user_id=v_uid))
     IS DISTINCT FROM public.badge_normalize_legal_username(v_app.legal_name) THEN
    RETURN jsonb_build_object('success',false,'error','Your username must still match the approved legal identity before payment');
  END IF;
  IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active');
  END IF;
  IF p_plan='permanent' AND (
    EXISTS(SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('pending','active','past_due'))
    OR EXISTS(SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='monthly'
        AND (status IN ('paid_pending_identity','active')
          OR (status IN ('pending','initialized') AND reserved_until>now())))
  ) THEN
    RETURN jsonb_build_object('success',false,'error','Finish or cancel your monthly verification checkout before purchasing permanent verification');
  END IF;
  IF p_plan='monthly' AND EXISTS(
    SELECT 1 FROM public.badge_purchase_orders
    WHERE user_id=v_uid AND plan='permanent'
      AND (status IN ('paid_pending_identity','active')
        OR (status IN ('pending','initialized') AND reserved_until>now()))
  ) THEN
    RETURN jsonb_build_object('success',false,'error','Finish or cancel your permanent verification checkout before purchasing monthly verification');
  END IF;
  IF p_plan='permanent' THEN
    SELECT permanent_price_kes,permanent_inventory_limit
    INTO v_price,v_inventory_limit FROM public.badge_pricing_settings WHERE id=true;
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active') OR
      (status IN ('pending','initialized') AND reserved_until>now())
    );
    IF v_count>=COALESCE(v_inventory_limit,1000) THEN
      RETURN jsonb_build_object('success',false,'error','All permanent verification badges have been sold or reserved');
    END IF;
    IF EXISTS (SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='permanent'
        AND status IN ('pending','initialized','paid_pending_identity','active')
        AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge purchase in progress');
    END IF;
  ELSE
    SELECT monthly_price_kes INTO v_price FROM public.badge_pricing_settings WHERE id=true;
    IF v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','The approved monthly plan has no configured price');
    END IF;
    IF EXISTS (SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status IN ('pending','active','past_due')) THEN
      RETURN jsonb_build_object('success',false,'error','You already have an active or pending monthly subscription');
    END IF;
  END IF;
  INSERT INTO public.badge_purchase_orders(user_id,plan,amount_kes,currency,status,reserved_until,renewal_channel)
  VALUES(v_uid,p_plan,v_price,'KES','pending',now()+interval '30 minutes',p_renewal_channel)
  RETURNING id INTO v_order;
  RETURN jsonb_build_object('success',true,'order_id',v_order,'plan',p_plan,
    'amount_kes',v_price,'currency','KES','renewal_channel',p_renewal_channel);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text,text) TO authenticated;
CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text)
RETURNS jsonb LANGUAGE sql SECURITY DEFINER SET search_path=public,pg_temp
AS $$ SELECT public.badge_create_purchase_order(p_plan,'card'); $$;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text) TO authenticated;

COMMIT;
