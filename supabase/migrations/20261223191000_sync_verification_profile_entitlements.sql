BEGIN;
CREATE OR REPLACE FUNCTION public.badge_apply_verified_payment(
  p_order_id uuid,p_paystack_reference text,p_paystack_transaction_id text,
  p_customer_code text DEFAULT NULL,p_authorization_code text DEFAULT NULL,
  p_subscription_code text DEFAULT NULL,p_payment_legal_name text DEFAULT NULL,
  p_renewal_channel text DEFAULT 'card'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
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
    IF v_count>=500 THEN UPDATE public.badge_purchase_orders SET status='refunded',updated_at=now() WHERE id=p_order_id; RETURN jsonb_build_object('success',false,'error','Permanent badge inventory is exhausted; payment requires refund'); END IF;
  END IF;
  UPDATE public.badge_purchase_orders SET status='paid_pending_identity',paystack_reference=p_paystack_reference,
    paystack_transaction_id=p_paystack_transaction_id,paystack_customer_code=p_customer_code,
    paystack_authorization_code=p_authorization_code,paystack_subscription_code=p_subscription_code,
    payment_legal_name=COALESCE(NULLIF(trim(COALESCE(p_payment_legal_name,'')),''),payment_legal_name),
    paid_at=now(),updated_at=now() WHERE id=p_order_id;
  IF NULLIF(trim(COALESCE(p_payment_legal_name,'')),'') IS NOT NULL THEN
    UPDATE public.badge_identity_applications
    SET payment_name=trim(p_payment_legal_name),
        payment_name_match=(lower(regexp_replace(trim(legal_name),'[[:space:]]+','','g'))=v_clean_payment_name),
        updated_at=now()
    WHERE user_id=v_order.user_id AND status IN ('pending','under_review','approved');
  END IF;
  IF v_order.plan='monthly' THEN
    SELECT COALESCE(current_period_end,now()) INTO v_period_start
    FROM public.badge_subscriptions WHERE user_id=v_order.user_id AND status IN ('active','expired','cancelled','past_due')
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
  v_approved:=FOUND AND v_app.status='approved'
    AND (v_app.payment_name_match OR v_app.payment_identity_verified_by_admin)
    AND (v_clean_payment_name='' OR lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g'))=v_clean_payment_name OR v_app.payment_identity_verified_by_admin);
  IF v_approved THEN
    INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
    VALUES(v_order.user_id,'verified',v_order.user_id,now(),true,'Paid verification; identity approved',
      CASE WHEN v_order.plan='permanent' THEN 'permanent' ELSE 'monthly' END,
      CASE WHEN v_order.plan='permanent' THEN NULL ELSE v_period_end END,v_order.id)
    ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=EXCLUDED.granted_by,granted_at=now(),
      meets_criteria=true,notes=EXCLUDED.notes,entitlement_type=EXCLUDED.entitlement_type,
      expires_at=EXCLUDED.expires_at,purchase_order_id=EXCLUDED.purchase_order_id;
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=p_order_id;
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles SET is_verified=true,
      verified_legal_name=(SELECT legal_name FROM public.badge_identity_applications WHERE user_id=v_order.user_id ORDER BY submitted_at DESC LIMIT 1),
      verified_at=now() WHERE user_id=v_order.user_id;
    IF v_order.plan='monthly' THEN UPDATE public.badge_subscriptions SET status='active',updated_at=now() WHERE order_id=p_order_id; END IF;
  END IF;
  RETURN jsonb_build_object('success',true,'status',CASE WHEN v_approved THEN 'active' ELSE 'paid_pending_identity' END,
    'identity_status',COALESCE(v_app.status,'not_submitted'),'payment_name_match',COALESCE(v_app.payment_name_match,false));
END;
$$;

CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(p_application_id uuid,p_decision text,p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_app public.badge_identity_applications%ROWTYPE;v_order public.badge_purchase_orders%ROWTYPE;v_period_end timestamptz;v_manual_payment_check boolean:=false;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN RAISE EXCEPTION 'Invalid review decision'; END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Identity application not found'; END IF;
  IF p_decision='approved' THEN
    SELECT * INTO v_order FROM public.badge_purchase_orders WHERE user_id=v_app.user_id AND status='paid_pending_identity'
      ORDER BY paid_at DESC LIMIT 1 FOR UPDATE;
    IF FOUND THEN
      IF v_order.payment_legal_name IS NOT NULL THEN
        IF lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g')) <>
           lower(regexp_replace(trim(v_order.payment_legal_name),'[[:space:]]+','','g')) THEN
          IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
            RAISE EXCEPTION 'Legal name does not match payment identity. A documented manual payment-identity check is required to override.';
          END IF;
          v_manual_payment_check:=true;
        END IF;
      ELSE
        IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
          RAISE EXCEPTION 'Paystack did not return a payer name. Add notes confirming the manual payment-identity check before approval.';
        END IF;
        v_manual_payment_check:=true;
      END IF;
    END IF;
  END IF;
  UPDATE public.badge_identity_applications SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,
    payment_identity_verified_by_admin=CASE WHEN p_decision='approved' AND v_manual_payment_check THEN true ELSE payment_identity_verified_by_admin END,
    payment_name_match=CASE WHEN p_decision='approved' AND v_manual_payment_check THEN true ELSE payment_name_match END,
    reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,
    jsonb_build_object('notes',p_notes,'manual_payment_identity_check',v_manual_payment_check));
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
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision,'badge_activated',p_decision='approved' AND v_order.id IS NOT NULL,'manual_payment_identity_check',v_manual_payment_check);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_review_identity(uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_identity(uuid,text,text) TO authenticated;
COMMIT;
CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(p_application_id uuid,p_decision text,p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_app public.badge_identity_applications%ROWTYPE;v_order public.badge_purchase_orders%ROWTYPE;v_period_end timestamptz;v_manual_payment_check boolean:=false;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN RAISE EXCEPTION 'Invalid review decision'; END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Identity application not found'; END IF;
  IF p_decision='approved' THEN
    SELECT * INTO v_order FROM public.badge_purchase_orders WHERE user_id=v_app.user_id AND status='paid_pending_identity'
      ORDER BY paid_at DESC LIMIT 1 FOR UPDATE;
    IF FOUND THEN
      IF v_order.payment_legal_name IS NOT NULL THEN
        IF lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g')) <>
           lower(regexp_replace(trim(v_order.payment_legal_name),'[[:space:]]+','','g')) THEN
          IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
            RAISE EXCEPTION 'Legal name does not match payment identity. A documented manual payment-identity check is required to override.';
          END IF;
          v_manual_payment_check:=true;
        END IF;
      ELSE
        IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
          RAISE EXCEPTION 'Paystack did not return a payer name. Add notes confirming the manual payment-identity check before approval.';
        END IF;
        v_manual_payment_check:=true;
      END IF;
    END IF;
  END IF;
  UPDATE public.badge_identity_applications SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,
    payment_identity_verified_by_admin=CASE WHEN p_decision='approved' AND v_manual_payment_check THEN true ELSE payment_identity_verified_by_admin END,
    payment_name_match=CASE WHEN p_decision='approved' AND v_manual_payment_check THEN true ELSE payment_name_match END,
    reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,
    jsonb_build_object('notes',p_notes,'manual_payment_identity_check',v_manual_payment_check));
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
    UPDATE public.profiles SET is_verified=true,verified_legal_name=v_app.legal_name,verified_at=now()
    WHERE user_id=v_app.user_id;
    IF v_order.plan='monthly' THEN UPDATE public.badge_subscriptions SET status='active',updated_at=now() WHERE order_id=v_order.id; END IF;
  END IF;
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision,'badge_activated',p_decision='approved' AND v_order.id IS NOT NULL,'manual_payment_identity_check',v_manual_payment_check);
END;
$$;
CREATE OR REPLACE FUNCTION public.badge_apply_verified_subscription_payment(
  p_subscription_code text,
  p_paystack_reference text,
  p_paystack_transaction_id text,
  p_amount_subunits bigint,
  p_currency text,
  p_period_end timestamptz DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_sub public.badge_subscriptions%ROWTYPE;
  v_order public.badge_purchase_orders%ROWTYPE;
  v_app public.badge_identity_applications%ROWTYPE;
  v_expected_subunits bigint;
  v_period_start timestamptz;
  v_period_end timestamptz;
  v_identity_ok boolean:=false;
BEGIN
  IF auth.role()<>'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_sub FROM public.badge_subscriptions WHERE paystack_subscription_code=p_subscription_code FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'error','Subscription not found'); END IF;
  SELECT * INTO v_order FROM public.badge_purchase_orders WHERE id=v_sub.order_id;
  IF NOT FOUND OR v_order.plan<>'monthly' THEN RETURN jsonb_build_object('success',false,'error','Monthly badge purchase order not found'); END IF;
  v_expected_subunits:=round(v_order.amount_kes*100)::bigint;
  IF p_paystack_reference IS NULL OR p_paystack_reference='' OR p_paystack_transaction_id IS NULL
     OR p_currency IS DISTINCT FROM 'KES' OR p_amount_subunits<>v_expected_subunits THEN
    RAISE EXCEPTION 'Recurring payment amount, currency or reference does not match the monthly badge plan';
  END IF;
  INSERT INTO public.badge_subscription_payments(
    subscription_id,user_id,order_id,paystack_reference,paystack_transaction_id,amount_kes,currency,status,paid_at,metadata
  ) VALUES(
    v_sub.id,v_sub.user_id,v_sub.order_id,p_paystack_reference,p_paystack_transaction_id,
    p_amount_subunits/100.0,'KES','success',now(),jsonb_build_object('subscription_code',p_subscription_code,'source','paystack_invoice')
  ) ON CONFLICT(paystack_reference) DO NOTHING;
  v_period_start:=GREATEST(COALESCE(v_sub.current_period_end,now()),now());
  v_period_end:=COALESCE(p_period_end,v_period_start+interval '1 month');
  UPDATE public.badge_subscriptions SET status='active',current_period_start=v_period_start,
    current_period_end=v_period_end,last_charge_at=now(),next_payment_at=v_period_end,updated_at=now()
  WHERE id=v_sub.id;
  SELECT * INTO v_app FROM public.badge_identity_applications
  WHERE user_id=v_sub.user_id ORDER BY submitted_at DESC LIMIT 1;
  v_identity_ok:=FOUND AND v_app.status='approved'
    AND (v_app.payment_name_match OR v_app.payment_identity_verified_by_admin);
  IF v_identity_ok THEN
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=v_sub.order_id;
    INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
    VALUES(v_sub.user_id,'verified',v_sub.user_id,now(),true,'Monthly paid verification; recurring payment verified','monthly',v_period_end,v_sub.order_id)
    ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_at=now(),meets_criteria=true,
      notes=EXCLUDED.notes,entitlement_type='monthly',expires_at=v_period_end,purchase_order_id=v_sub.order_id;
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles SET is_verified=true,verified_legal_name=v_app.legal_name,verified_at=now()
    WHERE user_id=v_sub.user_id;
  END IF;
  RETURN jsonb_build_object('success',true,'status','active','entitlement_active',v_identity_ok,'expires_at',v_period_end);
END;
$$;
CREATE OR REPLACE FUNCTION public.expire_monthly_badge_entitlements()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.badge_subscriptions SET status='expired',updated_at=now()
  WHERE status IN ('active','past_due','cancelled') AND current_period_end IS NOT NULL AND current_period_end<=now();
  PERFORM set_config('app.bypass_profile_guard','on',true);
  WITH expired AS (
    DELETE FROM public.verification_badges
    WHERE entitlement_type='monthly' AND expires_at IS NOT NULL AND expires_at<=now()
    RETURNING user_id
  )
  UPDATE public.profiles p SET is_verified=false,verified_legal_name=NULL,verified_at=NULL
  WHERE p.user_id IN (SELECT user_id FROM expired);
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.expire_monthly_badge_entitlements() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_monthly_badge_entitlements() TO service_role;
COMMIT;