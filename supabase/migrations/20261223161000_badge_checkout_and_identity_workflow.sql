BEGIN;
ALTER TABLE public.badge_purchase_orders
  ADD COLUMN IF NOT EXISTS payment_legal_name text,
  ADD COLUMN IF NOT EXISTS renewal_channel text NOT NULL DEFAULT 'card'
    CHECK (renewal_channel IN ('card','mpesa_manual'));

ALTER TABLE public.badge_pricing_settings
  ADD COLUMN IF NOT EXISTS paystack_plan_code text;

CREATE OR REPLACE FUNCTION public.badge_admin_set_monthly_price(p_price_kes numeric, p_enabled boolean DEFAULT true)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  IF p_enabled AND (p_price_kes IS NULL OR p_price_kes <= 0 OR p_price_kes > 100000) THEN
    RAISE EXCEPTION 'A valid monthly price is required';
  END IF;
  UPDATE public.badge_pricing_settings
  SET monthly_price_kes=CASE WHEN p_enabled THEN round(p_price_kes,2) ELSE NULL END,
      monthly_enabled=p_enabled,updated_by=auth.uid(),updated_at=now()
  WHERE id=true;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
  VALUES(auth.uid(),'monthly_price_updated','badge_pricing_settings',
         jsonb_build_object('monthly_price_kes',CASE WHEN p_enabled THEN round(p_price_kes,2) ELSE NULL END,'enabled',p_enabled));
  RETURN jsonb_build_object('success',true,'monthly_enabled',p_enabled,'monthly_price_kes',CASE WHEN p_enabled THEN round(p_price_kes,2) ELSE NULL END);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_set_monthly_price(numeric,boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_admin_set_monthly_price(numeric,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text, p_renewal_channel text DEFAULT 'card')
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
  IF p_renewal_channel NOT IN ('card','mpesa_manual') THEN RAISE EXCEPTION 'Invalid renewal channel'; END IF;
  IF p_plan='permanent' AND p_renewal_channel<>'card' THEN RAISE EXCEPTION 'Permanent badge is a one-time purchase'; END IF;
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
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active') OR
      (status IN ('pending','initialized') AND reserved_until>now())
    );
    IF v_count >= 500 THEN RETURN jsonb_build_object('success',false,'error','All 500 permanent verification badges have been sold or reserved.'); END IF;
    IF EXISTS (SELECT 1 FROM public.badge_purchase_orders WHERE user_id=v_uid AND plan='permanent' AND status IN ('pending','initialized','paid_pending_identity','active') AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge checkout in progress.');
    END IF;
  ELSE
    SELECT monthly_price_kes,monthly_enabled INTO v_price,v_monthly_enabled FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_monthly_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Monthly verification pricing has not yet been configured by BanterLore.');
    END IF;
    IF p_renewal_channel='card' AND NOT EXISTS (SELECT 1 FROM public.badge_pricing_settings WHERE id=true AND NULLIF(paystack_plan_code,'') IS NOT NULL) THEN
      RETURN jsonb_build_object('success',false,'error','Monthly card renewal plan is not configured yet.');
    END IF;
    IF EXISTS (SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status IN ('pending','active','past_due')) THEN
      RETURN jsonb_build_object('success',false,'error','You already have an active or pending monthly badge subscription.');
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
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_apply_verified_payment(
  p_order_id uuid,
  p_paystack_reference text,
  p_paystack_transaction_id text,
  p_customer_code text DEFAULT NULL,
  p_authorization_code text DEFAULT NULL,
  p_subscription_code text DEFAULT NULL,
  p_payment_legal_name text DEFAULT NULL,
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
  v_approved boolean := false;
BEGIN
  IF auth.role() <> 'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_order FROM public.badge_purchase_orders WHERE id=p_order_id FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'error','Purchase order not found'); END IF;
  IF v_order.status IN ('paid_pending_identity','active') THEN
    RETURN jsonb_build_object('success',true,'status',v_order.status,'idempotent',true);
  END IF;
  IF v_order.status NOT IN ('pending','initialized') OR v_order.reserved_until < now() THEN
    RETURN jsonb_build_object('success',false,'error','Purchase order is expired or not payable');
  END IF;
  IF p_paystack_reference IS NULL OR p_paystack_reference='' OR p_paystack_transaction_id IS NULL THEN
    RETURN jsonb_build_object('success',false,'error','Verified Paystack transaction identifiers are required');
  END IF;
  IF p_renewal_channel IS DISTINCT FROM v_order.renewal_channel THEN
    RETURN jsonb_build_object('success',false,'error','Payment renewal channel does not match the order');
  END IF;
  IF v_order.plan='permanent' THEN
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND status IN ('paid_pending_identity','active');
    IF v_count >= 500 THEN
      UPDATE public.badge_purchase_orders SET status='refunded',updated_at=now() WHERE id=p_order_id;
      RETURN jsonb_build_object('success',false,'error','Permanent badge inventory is exhausted; payment requires refund');
    END IF;
  END IF;
  UPDATE public.badge_purchase_orders SET
    status='paid_pending_identity',paystack_reference=p_paystack_reference,
    paystack_transaction_id=p_paystack_transaction_id,paystack_customer_code=p_customer_code,
    paystack_authorization_code=p_authorization_code,paystack_subscription_code=p_subscription_code,
    payment_legal_name=NULLIF(trim(COALESCE(p_payment_legal_name,'')),''),
    paid_at=now(),updated_at=now()
  WHERE id=p_order_id;

  IF v_order.plan='monthly' THEN
    INSERT INTO public.badge_subscriptions(user_id,order_id,paystack_subscription_code,paystack_customer_code,status,renewal_channel,current_period_start,current_period_end)
    VALUES(v_order.user_id,p_order_id,p_subscription_code,p_customer_code,'pending',v_order.renewal_channel,now(),now()+interval '1 month')
    ON CONFLICT DO NOTHING;
  ELSE
    INSERT INTO public.creator_onboarding_reviews(user_id,purchase_order_id,status,starts_at,ends_at)
    VALUES(v_order.user_id,p_order_id,'not_started',now(),now()+interval '30 days')
    ON CONFLICT (purchase_order_id) DO NOTHING;
  END IF;

  SELECT * INTO v_app FROM public.badge_identity_applications
  WHERE user_id=v_order.user_id ORDER BY submitted_at DESC LIMIT 1;
  v_approved := FOUND AND v_app.status='approved'
    AND v_app.payment_name_match
    AND lower(regexp_replace(trim(v_app.legal_name),'\\s+','','g')) =
        lower(regexp_replace(trim(COALESCE(p_payment_legal_name,'')),'\\s+','','g'));

  IF v_approved THEN
    INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
    VALUES(v_order.user_id,'verified',v_order.user_id,now(),true,'Paid verification; identity already approved',
      CASE WHEN v_order.plan='permanent' THEN 'permanent' ELSE 'monthly' END,
      CASE WHEN v_order.plan='permanent' THEN NULL ELSE now()+interval '1 month' END,v_order.id)
    ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=EXCLUDED.granted_by,granted_at=now(),
      meets_criteria=true,notes=EXCLUDED.notes,entitlement_type=EXCLUDED.entitlement_type,
      expires_at=EXCLUDED.expires_at,purchase_order_id=EXCLUDED.purchase_order_id;
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=p_order_id;
    IF v_order.plan='monthly' THEN
      UPDATE public.badge_subscriptions SET status='active',current_period_start=now(),current_period_end=now()+interval '1 month',updated_at=now()
      WHERE order_id=p_order_id;
    END IF;
  END IF;

  RETURN jsonb_build_object('success',true,'status',CASE WHEN v_approved THEN 'active' ELSE 'paid_pending_identity' END,
    'identity_status',COALESCE(v_app.status,'not_submitted'));
END;
$$;
REVOKE ALL ON FUNCTION public.badge_apply_verified_payment(uuid,text,text,text,text,text,text,text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.badge_apply_verified_payment(uuid,text,text,text,text,text,text,text) TO service_role;

CREATE OR REPLACE FUNCTION public.badge_submit_identity_application(
  p_legal_name text,
  p_date_of_birth date,
  p_handle text,
  p_document_type text,
  p_document_key text,
  p_document_sha256 text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_profile public.profiles%ROWTYPE;
  v_payment_name text;
  v_match boolean := false;
  v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF NULLIF(trim(COALESCE(p_legal_name,'')),'') IS NULL OR NULLIF(trim(COALESCE(p_handle,'')),'') IS NULL THEN
    RAISE EXCEPTION 'Legal name and handle are required';
  END IF;
  IF p_date_of_birth IS NULL OR p_date_of_birth > (current_date - interval '18 years')::date THEN
    RAISE EXCEPTION 'Verification badge identity review is restricted to people aged 18 or older';
  END IF;
  IF p_document_type NOT IN ('national_id','passport','drivers_license') THEN RAISE EXCEPTION 'Invalid identity document type'; END IF;
  IF p_document_key NOT LIKE ('identity-documents/' || v_uid::text || '/%') OR p_document_key LIKE '%..%' THEN
    RAISE EXCEPTION 'Identity document key is not owned by this account';
  END IF;
  IF p_document_sha256 !~ '^[a-fA-F0-9]{64}$' THEN RAISE EXCEPTION 'Invalid document digest'; END IF;
  SELECT * INTO v_profile FROM public.profiles WHERE user_id=v_uid FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Profile not found'; END IF;
  IF v_profile.username IS DISTINCT FROM p_handle THEN RAISE EXCEPTION 'Your handle changed while the identity application was being prepared'; END IF;
  IF v_profile.date_of_birth IS DISTINCT FROM p_date_of_birth THEN RAISE EXCEPTION 'Date of birth must match your BanterLore profile'; END IF;
  SELECT payment_legal_name INTO v_payment_name FROM public.badge_purchase_orders
  WHERE user_id=v_uid AND status IN ('paid_pending_identity','active')
  ORDER BY paid_at DESC LIMIT 1;
  IF v_payment_name IS NOT NULL THEN
    v_match := lower(regexp_replace(trim(v_payment_name),'\\s+','','g')) =
               lower(regexp_replace(trim(p_legal_name),'\\s+','','g'));
  END IF;
  INSERT INTO public.badge_identity_applications(
    user_id,legal_name,date_of_birth,handle_at_submission,payment_name,payment_name_match,
    id_document_type,id_document_key,id_document_sha256,status
  ) VALUES(v_uid,trim(p_legal_name),p_date_of_birth,p_handle,v_payment_name,v_match,p_document_type,p_document_key,lower(p_document_sha256),'pending')
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'application_id',v_id,'status','pending','payment_name_match',v_match);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_submit_identity_application(text,date,text,text,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_submit_identity_application(text,date,text,text,text,text) TO authenticated;

COMMIT;