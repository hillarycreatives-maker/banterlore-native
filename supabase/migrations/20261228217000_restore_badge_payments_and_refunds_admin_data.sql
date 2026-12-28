BEGIN;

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
  INTO v_sold,v_reserved FROM public.badge_purchase_orders WHERE plan='permanent';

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
      FROM public.badge_identity_applications a LEFT JOIN public.profiles p ON p.user_id=a.user_id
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
        o.renewal_channel,o.paystack_reference,o.paystack_transaction_id,o.created_at,o.paid_at
      FROM public.badge_purchase_orders o LEFT JOIN public.profiles p ON p.user_id=o.user_id
      ORDER BY o.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'subscriptions',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT s.id,s.user_id,p.username,s.order_id,s.status,s.renewal_channel,
        s.current_period_start,s.current_period_end,s.cancel_at_period_end,
        s.last_charge_at,s.next_payment_at,s.created_at
      FROM public.badge_subscriptions s LEFT JOIN public.profiles p ON p.user_id=s.user_id
      ORDER BY s.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'payments',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST) FROM (
      SELECT b.id,b.user_id,p.username,b.order_id,b.amount_kes,b.currency,
        b.status,b.paid_at,b.paystack_reference,b.created_at
      FROM public.badge_subscription_payments b LEFT JOIN public.profiles p ON p.user_id=b.user_id
      ORDER BY b.paid_at DESC NULLS LAST LIMIT 100
    ) x),'[]'::jsonb),
    'refunds',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.updated_at DESC) FROM (
      SELECT r.id,r.order_id,r.user_id,p.username,r.paystack_transaction_id,
        r.paystack_reference,r.amount_kes,r.currency,r.reason,r.status,
        r.paystack_refund_reference,r.updated_at
      FROM public.badge_refund_records r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      ORDER BY r.updated_at DESC LIMIT 100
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
      'payments_total',(SELECT count(*) FROM public.badge_subscription_payments),
      'refunds_pending',(SELECT count(*) FROM public.badge_refund_records WHERE status='pending'),
      'refunds_failed',(SELECT count(*) FROM public.badge_refund_records WHERE status='failed'),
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
