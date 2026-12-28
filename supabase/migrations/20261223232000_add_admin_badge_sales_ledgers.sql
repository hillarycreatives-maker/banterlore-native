BEGIN;

CREATE OR REPLACE FUNCTION public.badge_admin_get_sales_overview()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;

  RETURN jsonb_build_object(
    'pricing',
      COALESCE((
        SELECT jsonb_agg(to_jsonb(x))
        FROM (
          SELECT permanent_price_kes,monthly_price_kes,monthly_enabled
          FROM public.badge_pricing_settings WHERE id=true
        ) x
      ),'[]'::jsonb),
    'applications',
      COALESCE((
        SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC)
        FROM (
          SELECT a.id,a.user_id,p.username,a.legal_name,a.date_of_birth,
            a.handle_at_submission,a.payment_name,a.payment_name_match,
            a.payment_identity_verified_by_admin,a.id_document_type,
            a.id_document_key,a.status,a.submitted_at,a.reviewer_notes
          FROM public.badge_identity_applications a
          LEFT JOIN public.profiles p ON p.user_id=a.user_id
          WHERE a.status IN ('pending','under_review')
          ORDER BY a.submitted_at ASC LIMIT 100
        ) x
      ),'[]'::jsonb),
    'orders',
      COALESCE((
        SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC)
        FROM (
          SELECT o.id,o.user_id,p.username,o.plan,o.amount_kes,o.currency,o.status,
            o.renewal_channel,o.paystack_reference,o.paystack_transaction_id,
            o.created_at,o.paid_at
          FROM public.badge_purchase_orders o
          LEFT JOIN public.profiles p ON p.user_id=o.user_id
          ORDER BY o.created_at DESC LIMIT 100
        ) x
      ),'[]'::jsonb),
    'subscriptions',
      COALESCE((
        SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC)
        FROM (
          SELECT s.id,s.user_id,p.username,s.order_id,s.status,s.renewal_channel,
            s.current_period_start,s.current_period_end,s.cancel_at_period_end,
            s.last_charge_at,s.next_payment_at,s.created_at
          FROM public.badge_subscriptions s
          LEFT JOIN public.profiles p ON p.user_id=s.user_id
          ORDER BY s.created_at DESC LIMIT 100
        ) x
      ),'[]'::jsonb),
    'payments',
      COALESCE((
        SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST)
        FROM (
          SELECT b.id,b.user_id,p.username,b.order_id,b.amount_kes,b.currency,
            b.status,b.paid_at,b.paystack_reference,b.created_at
          FROM public.badge_subscription_payments b
          LEFT JOIN public.profiles p ON p.user_id=b.user_id
          ORDER BY b.paid_at DESC NULLS LAST LIMIT 100
        ) x
      ),'[]'::jsonb),
    'refunds',
      COALESCE((
        SELECT jsonb_agg(to_jsonb(x) ORDER BY x.updated_at DESC)
        FROM (
          SELECT r.id,r.order_id,r.user_id,p.username,r.paystack_transaction_id,
            r.paystack_reference,r.amount_kes,r.currency,r.reason,r.status,
            r.paystack_refund_reference,r.updated_at
          FROM public.badge_refund_records r
          LEFT JOIN public.profiles p ON p.user_id=r.user_id
          ORDER BY r.updated_at DESC LIMIT 100
        ) x
      ),'[]'::jsonb),
    'summary',jsonb_build_object(
      'orders_total',(SELECT count(*) FROM public.badge_purchase_orders),
      'orders_paid',(SELECT count(*) FROM public.badge_purchase_orders WHERE status IN ('paid_pending_identity','active')),
      'subscriptions_active',(SELECT count(*) FROM public.badge_subscriptions WHERE status='active'),
      'payments_total',(SELECT count(*) FROM public.badge_subscription_payments),
      'refunds_pending',(SELECT count(*) FROM public.badge_refund_records WHERE status='pending'),
      'refunds_failed',(SELECT count(*) FROM public.badge_refund_records WHERE status='failed')
    )
  );
END;
$$;

REVOKE ALL ON FUNCTION public.badge_admin_get_sales_overview() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_get_sales_overview() TO authenticated;

COMMIT;