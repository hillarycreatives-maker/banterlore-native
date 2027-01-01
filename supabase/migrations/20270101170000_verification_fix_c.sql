-- Screenshot fix C: Verification tab + Verification & Monetization page.
-- Prepared 2027-01-01, NOT applied. Live preflight (read-only) that day:
--   verification_badges: 11 rows / 11 users, all entitlement_type='legacy',
--     purchase_order_id IS NULL, granted_by IS NULL (manually verified,
--     source legacy_unknown), all active; profiles.is_verified matches 11/11.
--   badge_purchase_orders: 2 (1 monthly expired, 1 permanent expired), 0 paid.
--   badge_identity_applications / verification_requests /
--     creator_monetization_applications: 0 rows.
-- Root causes fixed here:
--   1. badge_admin_get_sales_overview 'onboarding' jsonb_agg ordered by
--      x.created_at, but the derived table selects submitted_at (no
--      created_at) -> ERROR column x.created_at does not exist. The whole
--      Verification & Monetization page failed to load.
--   2. Six live RPCs INSERT badge_type into verification_badges, which has
--      no such column (badge_admin_review_identity,
--      badge_admin_confirm_payment_identity, badge_apply_verified_payment,
--      badge_apply_verified_subscription_payment, apply_verified_identity,
--      claim_artist_profile) -> approve/pay activation would fail at
--      runtime. Add the column they already write.
--   3. verification_requests has RLS enabled and zero policies -> every
--      client read/write is denied (Requests tab can never show rows).
--   4. Overview returned no badge holders/buyers, so neither native nor web
--      could list current holders (incl. manually verified) or buyers by
--      permanent/monthly tier. Added 'holders' (ALL sources incl.
--      legacy_unknown) + 'buyers' (paid orders by plan) + summary counts.
--      No legal name / DOB / document keys in holders/buyers payloads.
--   5. Overview gate tightened is_platform_admin -> super-admin only
--      (Hillary's rule; live user_roles has exactly 1 super_admin, 0 admin).
-- Idempotent: safe to re-run. No data rows are changed except badge_type
-- backfill to the value every writer already uses.

BEGIN;

ALTER TABLE public.verification_badges
  ADD COLUMN IF NOT EXISTS badge_type text NOT NULL DEFAULT 'verified';
UPDATE public.verification_badges SET badge_type='verified'
  WHERE badge_type IS NULL OR btrim(badge_type)='';

DROP POLICY IF EXISTS verification_requests_super_admin_select ON public.verification_requests;
CREATE POLICY verification_requests_super_admin_select
  ON public.verification_requests FOR SELECT TO authenticated
  USING (public.bl_is_super_admin());
DROP POLICY IF EXISTS verification_requests_super_admin_update ON public.verification_requests;
CREATE POLICY verification_requests_super_admin_update
  ON public.verification_requests FOR UPDATE TO authenticated
  USING (public.bl_is_super_admin()) WITH CHECK (public.bl_is_super_admin());
-- Owners may still create/read their own request (consumer flow).
DROP POLICY IF EXISTS verification_requests_owner_insert ON public.verification_requests;
CREATE POLICY verification_requests_owner_insert
  ON public.verification_requests FOR INSERT TO authenticated
  WITH CHECK (auth.uid() = user_id);
DROP POLICY IF EXISTS verification_requests_owner_select ON public.verification_requests;
CREATE POLICY verification_requests_owner_select
  ON public.verification_requests FOR SELECT TO authenticated
  USING (auth.uid() = user_id);

CREATE OR REPLACE FUNCTION public.badge_admin_get_sales_overview()
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid:=auth.uid();
  v_limit integer;
  v_sold integer;
  v_reserved integer;
BEGIN
  PERFORM public.bl_require_super_admin();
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
    'onboarding',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC NULLS LAST) FROM (
      SELECT r.id,r.user_id,p.username,p.display_name,r.status,r.starts_at,r.ends_at,
        r.original_content_declared,r.watermark_free_declared,r.ai_generated_content_declared,
        r.ai_content_details,r.submitted_at,r.reviewer_notes,r.monetization_eligible_at
      FROM public.creator_onboarding_reviews r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      WHERE r.status IN ('submitted','under_review','completed','rejected')
      ORDER BY r.submitted_at ASC NULLS LAST LIMIT 200
    ) x),'[]'::jsonb),
    'monetization',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT m.id,m.user_id,p.username,p.display_name,m.pathway,m.status,
        m.eligibility_snapshot,m.applicant_notes,m.reviewer_notes,m.submitted_at
      FROM public.creator_monetization_applications m LEFT JOIN public.profiles p ON p.user_id=m.user_id
      WHERE m.status IN ('pending','under_review')
      ORDER BY m.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'holders',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.granted_at DESC NULLS LAST) FROM (
      SELECT b.id,b.user_id,p.username,p.display_name,p.avatar_url,
        CASE WHEN b.purchase_order_id IS NOT NULL THEN 'purchased'
             WHEN b.granted_by IS NOT NULL THEN 'admin_granted'
             ELSE 'legacy_unknown' END AS source,
        COALESCE(b.entitlement_type,'legacy') AS entitlement_type,
        b.granted_at,b.expires_at,
        (b.expires_at IS NULL OR b.expires_at>now()) AS is_active,
        b.purchase_order_id,b.notes
      FROM public.verification_badges b
      LEFT JOIN public.profiles p ON p.user_id=b.user_id
      ORDER BY b.granted_at DESC NULLS LAST LIMIT 1000
    ) x),'[]'::jsonb),
    'buyers',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST) FROM (
      SELECT o.id AS order_id,o.user_id,p.username,p.display_name,p.avatar_url,
        o.plan,o.amount_kes,o.currency,o.status,o.paid_at,o.created_at,
        (b.id IS NOT NULL) AS badge_active,
        b.entitlement_type,b.expires_at
      FROM public.badge_purchase_orders o
      LEFT JOIN public.profiles p ON p.user_id=o.user_id
      LEFT JOIN public.verification_badges b
        ON b.purchase_order_id=o.id AND (b.expires_at IS NULL OR b.expires_at>now())
      WHERE o.status IN ('paid_pending_identity','active')
      ORDER BY o.paid_at DESC NULLS LAST LIMIT 500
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
      'pending_monetization_reviews',(SELECT count(*) FROM public.creator_monetization_applications WHERE status IN ('pending','under_review')),
      'holders_total',(SELECT count(*) FROM public.verification_badges),
      'holders_active',(SELECT count(*) FROM public.verification_badges WHERE expires_at IS NULL OR expires_at>now()),
      'holders_purchased',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NOT NULL),
      'holders_admin_granted',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NULL AND granted_by IS NOT NULL),
      'holders_legacy_unknown',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NULL AND granted_by IS NULL),
      'holders_monthly',(SELECT count(*) FROM public.verification_badges WHERE entitlement_type='monthly'),
      'holders_permanent',(SELECT count(*) FROM public.verification_badges WHERE entitlement_type='permanent'),
      'holders_legacy',(SELECT count(*) FROM public.verification_badges WHERE COALESCE(entitlement_type,'legacy')='legacy')
    )
  );
END;
$function$;

REVOKE ALL ON FUNCTION public.badge_admin_get_sales_overview() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_get_sales_overview() TO authenticated;
-- admin_list_badge_holders already exists live, super-admin gated, and
-- already returns every holder incl. legacy_unknown: no change needed.

COMMIT;
