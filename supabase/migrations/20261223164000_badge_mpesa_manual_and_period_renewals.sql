BEGIN;
CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text, p_renewal_channel text DEFAULT 'card')
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_uid uuid:=auth.uid(); v_dob date; v_order uuid; v_count integer; v_price numeric(12,2); v_enabled boolean;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_plan NOT IN ('permanent','monthly') OR p_renewal_channel NOT IN ('card','mpesa_manual') THEN RAISE EXCEPTION 'Invalid badge plan or payment channel'; END IF;
  SELECT date_of_birth INTO v_dob FROM public.profiles WHERE user_id=v_uid;
  IF v_dob IS NULL OR v_dob > (current_date - interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification badge purchases are available only to people aged 18 or older. Add and verify your date of birth first.');
  END IF;
  IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active.');
  END IF;
  IF p_plan='permanent' THEN
    SELECT permanent_price_kes INTO v_price FROM public.badge_pricing_settings WHERE id=true;
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (status IN ('paid_pending_identity','active') OR (status IN ('pending','initialized') AND reserved_until>now()));
    IF v_count>=500 THEN RETURN jsonb_build_object('success',false,'error','All 500 permanent verification badges have been sold or reserved.'); END IF;
    IF EXISTS(SELECT 1 FROM public.badge_purchase_orders WHERE user_id=v_uid AND plan='permanent' AND status IN ('pending','initialized','paid_pending_identity','active') AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge checkout in progress.');
    END IF;
  ELSE
    SELECT monthly_price_kes,monthly_enabled INTO v_price,v_enabled FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_enabled,false) OR v_price IS NULL THEN RETURN jsonb_build_object('success',false,'error','Monthly verification pricing has not yet been configured by BanterLore.'); END IF;
    IF p_renewal_channel='card' AND NOT EXISTS(SELECT 1 FROM public.badge_pricing_settings WHERE id=true AND NULLIF(paystack_plan_code,'') IS NOT NULL) THEN
      RETURN jsonb_build_object('success',false,'error','Monthly card renewal plan is not configured yet.');
    END IF;
    IF EXISTS(SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status IN ('pending','past_due')) THEN
      RETURN jsonb_build_object('success',false,'error','Your monthly verification payment needs attention before another renewal.');
    END IF;
    IF EXISTS(SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status='active'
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

CREATE OR REPLACE FUNCTION public.badge_apply_verified_payment(
  p_order_id uuid,p_paystack_reference text,p_paystack_transaction_id text,
  p_customer_code text DEFAULT NULL,p_authorization_code text DEFAULT NULL,
  p_subscription_code text DEFAULT NULL,p_payment_legal_name text DEFAULT NULL,
  p_renewal_channel text DEFAULT 'card'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_order public.badge_purchase_orders%ROWTYPE;
  v_count integer;
  v_app public.badge_identity_applications%ROWTYPE;
  v_approved boolean:=false;
  v_period_start timestamptz:=now();
  v_period_end timestamptz:=now()+interval '1 month';
  v_clean_payment_name text:=lower(regexp_replace(trim(COALESCE(p_payment_legal_name,'')),'[[:space:]]+','','g'));
BEGIN
  IF auth.role()<>'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_order FROM public.badge_purchase_orders WHERE id=p_order_id FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'error','Purchase order not found'); END IF;
  IF v_order.status IN ('paid_pending_identity','active') THEN RETURN jsonb_build_object('success',true,'status',v_order.status,'idempotent',true); END IF;
  IF v_order.status NOT IN ('pending','initialized') OR v_order.reserved_until<now() THEN RETURN jsonb_build_object('success',false,'error','Purchase order is expired or not payable'); END IF;
  IF p_paystack_reference IS NULL OR p_paystack_reference='' OR p_paystack_transaction_id IS NULL THEN RETURN jsonb_build_object('success',false,'error','Verified Paystack transaction identifiers are required'); END IF;
  IF p_renewal_channel IS DISTINCT FROM v_order.renewal_channel THEN RETURN jsonb_build_object('success',false,'error','Payment channel does not match the order'); END IF;
  IF v_order.plan='permanent' THEN
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders WHERE plan='permanent' AND status IN ('paid_pending_identity','active');
    IF v_count>=500 THEN
      UPDATE public.badge_purchase_orders SET status='refunded',updated_at=now() WHERE id=p_order_id;
      RETURN jsonb_build_object('success',false,'error','Permanent badge inventory is exhausted; payment requires refund');
    END IF;
  END IF;
  UPDATE public.badge_purchase_orders SET status='paid_pending_identity',paystack_reference=p_paystack_reference,
    paystack_transaction_id=p_paystack_transaction_id,paystack_customer_code=p_customer_code,
    paystack_authorization_code=p_authorization_code,paystack_subscription_code=p_subscription_code,
    payment_legal_name=NULLIF(trim(COALESCE(p_payment_legal_name,'')),''),
    paid_at=now(),updated_at=now() WHERE id=p_order_id;

  UPDATE public.badge_identity_applications
  SET payment_name=NULLIF(trim(COALESCE(p_payment_legal_name,'')),''),
      payment_name_match=(lower(regexp_replace(trim(legal_name),'[[:space:]]+','','g'))=v_clean_payment_name),
      updated_at=now()
  WHERE user_id=v_order.user_id AND status IN ('pending','under_review','approved');

  IF v_order.plan='monthly' THEN
    SELECT COALESCE(current_period_end,now()) INTO v_period_start
    FROM public.badge_subscriptions
    WHERE user_id=v_order.user_id AND status IN ('active','expired','cancelled','past_due')
    ORDER BY created_at DESC LIMIT 1 FOR UPDATE;
    v_period_start:=GREATEST(COALESCE(v_period_start,now()),now());
    v_period_end:=v_period_start+interval '1 month';
    UPDATE public.badge_subscriptions SET order_id=p_order_id,
      paystack_subscription_code=COALESCE(p_subscription_code,paystack_subscription_code),
      paystack_customer_code=COALESCE(p_customer_code,paystack_customer_code),
      status='pending',renewal_channel=v_order.renewal_channel,
      current_period_start=v_period_start,current_period_end=v_period_end,updated_at=now()
    WHERE user_id=v_order.user_id AND status IN ('active','expired','cancelled','past_due');
    IF NOT FOUND THEN
      INSERT INTO public.badge_subscriptions(user_id,order_id,paystack_subscription_code,paystack_customer_code,status,renewal_channel,current_period_start,current_period_end)
      VALUES(v_order.user_id,p_order_id,p_subscription_code,p_customer_code,'pending',v_order.renewal_channel,v_period_start,v_period_end);
    END IF;
  ELSE
    INSERT INTO public.creator_onboarding_reviews(user_id,purchase_order_id,status,starts_at,ends_at)
    VALUES(v_order.user_id,p_order_id,'not_started',now(),now()+interval '30 days')
    ON CONFLICT(purchase_order_id) DO NOTHING;
  END IF;

  SELECT * INTO v_app FROM public.badge_identity_applications WHERE user_id=v_order.user_id ORDER BY submitted_at DESC LIMIT 1;
  v_approved:=FOUND AND v_app.status='approved' AND v_app.payment_name_match
    AND lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g'))=v_clean_payment_name;

  IF v_approved THEN
    INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
    VALUES(v_order.user_id,'verified',v_order.user_id,now(),true,'Paid verification; identity approved',
      CASE WHEN v_order.plan='permanent' THEN 'permanent' ELSE 'monthly' END,
      CASE WHEN v_order.plan='permanent' THEN NULL ELSE v_period_end END,v_order.id)
    ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=EXCLUDED.granted_by,granted_at=now(),
      meets_criteria=true,notes=EXCLUDED.notes,entitlement_type=EXCLUDED.entitlement_type,
      expires_at=EXCLUDED.expires_at,purchase_order_id=EXCLUDED.purchase_order_id;
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=p_order_id;
    IF v_order.plan='monthly' THEN
      UPDATE public.badge_subscriptions SET status='active',updated_at=now() WHERE order_id=p_order_id;
    END IF;
  END IF;
  RETURN jsonb_build_object('success',true,'status',CASE WHEN v_approved THEN 'active' ELSE 'paid_pending_identity' END,
    'identity_status',COALESCE(v_app.status,'not_submitted'),'payment_name_match',COALESCE(v_app.payment_name_match,false));
END;
$$;
REVOKE ALL ON FUNCTION public.badge_apply_verified_payment(uuid,text,text,text,text,text,text,text) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.badge_apply_verified_payment(uuid,text,text,text,text,text,text,text) TO service_role;

CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(p_application_id uuid,p_decision text,p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_app public.badge_identity_applications%ROWTYPE;v_order public.badge_purchase_orders%ROWTYPE;v_period_end timestamptz;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN RAISE EXCEPTION 'Invalid review decision'; END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Identity application not found'; END IF;
  IF p_decision='approved' THEN
    SELECT * INTO v_order FROM public.badge_purchase_orders WHERE user_id=v_app.user_id AND status='paid_pending_identity'
      ORDER BY paid_at DESC LIMIT 1 FOR UPDATE;
    IF FOUND AND (NOT COALESCE(v_app.payment_name_match,false)
      OR lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g')) <>
         lower(regexp_replace(trim(COALESCE(v_order.payment_legal_name,'')),'[[:space:]]+','','g'))) THEN
      RAISE EXCEPTION 'Identity legal name must match the Paystack payment identity before approval';
    END IF;
  END IF;
  UPDATE public.badge_identity_applications SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,jsonb_build_object('notes',p_notes));
  IF p_decision='approved' AND v_order.id IS NOT NULL THEN
    SELECT current_period_end INTO v_period_end FROM public.badge_subscriptions WHERE order_id=v_order.id LIMIT 1;
    INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
    VALUES(v_app.user_id,'verified',auth.uid(),now(),true,
      CASE WHEN v_order.plan='permanent' THEN 'Permanent paid verification; identity approved' ELSE 'Monthly paid verification; identity approved' END,
      CASE WHEN v_order.plan='permanent' THEN 'permanent' ELSE 'monthly' END,
      CASE WHEN v_order.plan='permanent' THEN NULL ELSE COALESCE(v_period_end,now()+interval '1 month') END,v_order.id)
    ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=auth.uid(),granted_at=now(),
      meets_criteria=true,notes=EXCLUDED.notes,entitlement_type=EXCLUDED.entitlement_type,
      expires_at=EXCLUDED.expires_at,purchase_order_id=EXCLUDED.purchase_order_id;
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=v_order.id;
    IF v_order.plan='monthly' THEN UPDATE public.badge_subscriptions SET status='active',updated_at=now() WHERE order_id=v_order.id; END IF;
  END IF;
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision,'badge_activated',p_decision='approved' AND v_order.id IS NOT NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_review_identity(uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_identity(uuid,text,text) TO authenticated;
COMMIT;