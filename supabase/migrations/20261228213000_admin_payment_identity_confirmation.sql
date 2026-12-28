BEGIN;

CREATE OR REPLACE FUNCTION public.badge_admin_confirm_payment_identity(
  p_application_id uuid,p_notes text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_app public.badge_identity_applications%ROWTYPE;
  v_order public.badge_purchase_orders%ROWTYPE;
  v_subscription public.badge_subscriptions%ROWTYPE;
  v_period_end timestamptz;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
    RAISE EXCEPTION 'Document the manual payment-identity confirmation reason';
  END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications
  WHERE id=p_application_id AND status='approved' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Approved identity application not found'; END IF;

  SELECT * INTO v_order FROM public.badge_purchase_orders
  WHERE user_id=v_app.user_id AND plan=v_app.requested_plan
    AND status='paid_pending_identity'
  ORDER BY paid_at DESC LIMIT 1 FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'No paid badge order is awaiting payment-identity confirmation'; END IF;

  IF v_app.payment_name_match THEN
    RAISE EXCEPTION 'Payment identity already matches; refresh badge status instead';
  END IF;

  UPDATE public.badge_identity_applications
  SET payment_identity_verified_by_admin=true,updated_at=now()
  WHERE id=v_app.id;

  IF v_order.plan='monthly' THEN
    SELECT * INTO v_subscription FROM public.badge_subscriptions
    WHERE order_id=v_order.id AND user_id=v_order.user_id FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Monthly subscription record is missing'; END IF;
    v_period_end:=COALESCE(v_subscription.current_period_end,now()+interval '1 month');
  END IF;

  INSERT INTO public.verification_badges(
    user_id,badge_type,granted_by,granted_at,meets_criteria,notes,
    entitlement_type,expires_at,purchase_order_id
  ) VALUES(
    v_order.user_id,'verified',auth.uid(),now(),true,
    CASE WHEN v_order.plan='permanent' THEN 'Permanent paid verification; payment identity manually confirmed'
      ELSE 'Monthly paid verification; payment identity manually confirmed' END,
    v_order.plan,CASE WHEN v_order.plan='permanent' THEN NULL ELSE v_period_end END,v_order.id
  )
  ON CONFLICT(user_id) DO UPDATE SET
    badge_type='verified',granted_by=auth.uid(),granted_at=now(),meets_criteria=true,
    notes=EXCLUDED.notes,entitlement_type=EXCLUDED.entitlement_type,
    expires_at=EXCLUDED.expires_at,purchase_order_id=EXCLUDED.purchase_order_id;

  UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=v_order.id;
  PERFORM set_config('app.bypass_profile_guard','on',true);
  UPDATE public.profiles SET is_verified=true,verified_legal_name=v_app.legal_name,verified_at=now()
  WHERE user_id=v_order.user_id;

  IF v_order.plan='monthly' THEN
    UPDATE public.badge_subscriptions SET status='active',updated_at=now() WHERE id=v_subscription.id;
  ELSE
    INSERT INTO public.creator_onboarding_reviews(user_id,purchase_order_id,status,starts_at,ends_at)
    VALUES(v_order.user_id,v_order.id,'not_started',now(),now()+interval '30 days')
    ON CONFLICT(purchase_order_id) DO NOTHING;
  END IF;

  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_order.user_id,'payment_identity_manually_confirmed','badge_identity_application',v_app.id,
    jsonb_build_object('order_id',v_order.id,'payment_name',v_app.payment_name,'notes',p_notes));
  RETURN jsonb_build_object('success',true,'application_id',v_app.id,'order_id',v_order.id,
    'badge_activated',true,'entitlement_type',v_order.plan);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_confirm_payment_identity(uuid,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_confirm_payment_identity(uuid,text) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_admin_get_sales_overview()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_limit integer;
  v_sold integer;
  v_reserved integer;
BEGIN
  IF v_uid IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  SELECT permanent_inventory_limit INTO v_limit FROM public.badge_pricing_settings WHERE id=true;
  SELECT count(*) FILTER (WHERE status IN ('paid_pending_identity','active')),
         count(*) FILTER (WHERE status IN ('pending','initialized') AND reserved_until>now())
  INTO v_sold,v_reserved
  FROM public.badge_purchase_orders WHERE plan='permanent';

  RETURN jsonb_build_object(
    'pricing',COALESCE((SELECT to_jsonb(x) FROM (
      SELECT permanent_price_kes,permanent_enabled,permanent_inventory_limit,
        monthly_price_kes,monthly_enabled FROM public.badge_pricing_settings WHERE id=true
    ) x),'{}'::jsonb),
    'applications',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT a.id,a.user_id,p.username,p.display_name,a.legal_name,a.date_of_birth,
        a.handle_at_submission,a.requested_plan,a.payment_name,a.payment_name_match,
        a.payment_identity_verified_by_admin,a.id_document_type,a.id_document_key,
        a.status,a.submitted_at,a.reviewer_notes
      FROM public.badge_identity_applications a
      LEFT JOIN public.profiles p ON p.user_id=a.user_id
      WHERE a.status IN ('pending','under_review','resubmission_required')
      ORDER BY a.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'payment_identity_reviews',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at ASC) FROM (
      SELECT a.id AS application_id,o.id AS order_id,o.user_id,p.username,p.display_name,
        a.legal_name,a.payment_name,a.payment_name_match,a.id_document_type,a.id_document_key,
        o.plan,o.amount_kes,o.paid_at
      FROM public.badge_identity_applications a
      JOIN public.badge_purchase_orders o ON o.user_id=a.user_id
        AND o.plan=a.requested_plan AND o.status='paid_pending_identity'
      LEFT JOIN public.profiles p ON p.user_id=o.user_id
      WHERE a.status='approved' AND a.payment_identity_verified_by_admin=false
      ORDER BY o.paid_at ASC LIMIT 100
    ) x),'[]'::jsonb),
    'orders',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT o.id,o.user_id,p.username,o.plan,o.amount_kes,o.currency,o.status,
        o.renewal_channel,o.created_at,o.paid_at
      FROM public.badge_purchase_orders o LEFT JOIN public.profiles p ON p.user_id=o.user_id
      ORDER BY o.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'subscriptions',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT s.id,s.user_id,p.username,s.status,s.renewal_channel,s.current_period_start,
        s.current_period_end,s.cancel_at_period_end,s.created_at
      FROM public.badge_subscriptions s LEFT JOIN public.profiles p ON p.user_id=s.user_id
      ORDER BY s.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'onboarding',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at ASC) FROM (
      SELECT r.id,r.user_id,p.username,p.display_name,r.status,r.starts_at,r.ends_at,
        r.original_content_declared,r.watermark_free_declared,r.ai_generated_content_declared,
        r.ai_content_details,r.submitted_at,r.reviewer_notes,r.monetization_eligible_at
      FROM public.creator_onboarding_reviews r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      WHERE r.status IN ('submitted','under_review','completed','rejected')
      ORDER BY r.created_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'monetization',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT m.id,m.user_id,p.username,p.display_name,m.pathway,m.status,
        m.eligibility_snapshot,m.applicant_notes,m.reviewer_notes,m.submitted_at
      FROM public.creator_monetization_applications m LEFT JOIN public.profiles p ON p.user_id=m.user_id
      WHERE m.status IN ('pending','under_review')
      ORDER BY m.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'summary',jsonb_build_object(
      'orders_total',(SELECT count(*) FROM public.badge_purchase_orders),
      'orders_paid',(SELECT count(*) FROM public.badge_purchase_orders WHERE status IN ('paid_pending_identity','active')),
      'subscriptions_active',(SELECT count(*) FROM public.badge_subscriptions WHERE status='active'),
      'permanent_sold',COALESCE(v_sold,0),
      'permanent_reserved',COALESCE(v_reserved,0),
      'permanent_remaining',GREATEST(0,COALESCE(v_limit,1000)-COALESCE(v_sold,0)-COALESCE(v_reserved,0)),
      'pending_identity_reviews',(SELECT count(*) FROM public.badge_identity_applications WHERE status IN ('pending','under_review','resubmission_required')),
      'pending_payment_identity_reviews',(SELECT count(*) FROM public.badge_purchase_orders WHERE status='paid_pending_identity'),
      'pending_monetization_reviews',(SELECT count(*) FROM public.creator_monetization_applications WHERE status IN ('pending','under_review'))
    )
  );
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_get_sales_overview() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_get_sales_overview() TO authenticated;

COMMIT;
