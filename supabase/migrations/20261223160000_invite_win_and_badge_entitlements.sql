-- BanterLore: new 60-day Invite & Win competition and paid verification entitlements.
-- This is additive: legacy referral records are retained for audit/history, but legacy
-- referral RPC entry points are disabled so they cannot credit the retired system.

BEGIN;

CREATE TABLE IF NOT EXISTS public.invite_win_campaigns (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name text NOT NULL DEFAULT 'BanterLore Invite & Win',
  status text NOT NULL DEFAULT 'draft' CHECK (status IN ('draft','published','paused','completed','cancelled')),
  duration_days integer NOT NULL DEFAULT 60 CHECK (duration_days = 60),
  referral_target integer NOT NULL DEFAULT 5 CHECK (referral_target = 5),
  prize_pool_kes numeric(12,2) NOT NULL DEFAULT 50000 CHECK (prize_pool_kes = 50000),
  prizes jsonb NOT NULL DEFAULT '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb,
  starts_at timestamptz,
  ends_at timestamptz,
  published_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  created_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK ((status <> 'published') OR (starts_at IS NOT NULL AND ends_at = starts_at + interval '60 days'))
);

CREATE UNIQUE INDEX IF NOT EXISTS invite_win_one_published_campaign
  ON public.invite_win_campaigns ((status)) WHERE status = 'published';

CREATE TABLE IF NOT EXISTS public.invite_win_attributions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  campaign_id uuid NOT NULL REFERENCES public.invite_win_campaigns(id) ON DELETE CASCADE,
  inviter_user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  invitee_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  device_hash text NOT NULL UNIQUE,
  install_referrer text,
  install_begin_at timestamptz,
  referrer_click_at timestamptz,
  source text NOT NULL DEFAULT 'play_install_referrer',
  integrity_verdict text NOT NULL CHECK (integrity_verdict IN ('MEETS_DEVICE_INTEGRITY','MEETS_BASIC_INTEGRITY','MEETS_STRONG_INTEGRITY')),
  app_recognition_verdict text NOT NULL CHECK (app_recognition_verdict = 'PLAY_RECOGNIZED'),
  licensing_verdict text NOT NULL CHECK (licensing_verdict = 'LICENSED'),
  ip_hash text,
  status text NOT NULL DEFAULT 'installed' CHECK (status IN ('installed','registered','rejected','under_review')),
  rejection_reason text,
  risk_score integer NOT NULL DEFAULT 0 CHECK (risk_score BETWEEN 0 AND 100),
  risk_flags text[] NOT NULL DEFAULT '{}',
  installed_at timestamptz NOT NULL DEFAULT now(),
  registered_at timestamptz,
  credited_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK (invitee_user_id IS NULL OR invitee_user_id <> inviter_user_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS invite_win_one_invitee_per_campaign
  ON public.invite_win_attributions(campaign_id, invitee_user_id)
  WHERE invitee_user_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS invite_win_attributions_inviter_idx
  ON public.invite_win_attributions(campaign_id, inviter_user_id, status);
CREATE INDEX IF NOT EXISTS invite_win_attributions_campaign_status_idx
  ON public.invite_win_attributions(campaign_id, status, registered_at);

CREATE TABLE IF NOT EXISTS public.invite_win_winners (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  campaign_id uuid NOT NULL REFERENCES public.invite_win_campaigns(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  competition_rank integer NOT NULL CHECK (competition_rank BETWEEN 1 AND 5),
  referrals_count integer NOT NULL CHECK (referrals_count >= 5),
  tied_users integer NOT NULL DEFAULT 1 CHECK (tied_users >= 1),
  prize_amount_kes numeric(12,2) NOT NULL CHECK (prize_amount_kes >= 0),
  payout_status text NOT NULL DEFAULT 'pending' CHECK (payout_status IN ('pending','approved','paid','held','cancelled')),
  payout_reference text,
  approved_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  paid_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (campaign_id, user_id)
);

CREATE TABLE IF NOT EXISTS public.badge_identity_applications (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  legal_name text NOT NULL,
  date_of_birth date NOT NULL,
  handle_at_submission text NOT NULL,
  payment_name text,
  payment_name_match boolean NOT NULL DEFAULT false,
  id_document_type text NOT NULL CHECK (id_document_type IN ('national_id','passport','drivers_license')),
  id_document_key text NOT NULL,
  id_document_sha256 text NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','under_review','approved','rejected','resubmission_required')),
  reviewer_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  reviewer_notes text,
  submitted_at timestamptz NOT NULL DEFAULT now(),
  reviewed_at timestamptz,
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK (date_of_birth <= (current_date - interval '18 years')::date)
);
CREATE INDEX IF NOT EXISTS badge_identity_applications_user_idx
  ON public.badge_identity_applications(user_id, submitted_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS badge_identity_one_open_application
  ON public.badge_identity_applications(user_id)
  WHERE status IN ('pending','under_review','resubmission_required');

CREATE TABLE IF NOT EXISTS public.badge_purchase_orders (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  plan text NOT NULL CHECK (plan IN ('permanent','monthly')),
  amount_kes numeric(12,2) NOT NULL CHECK (amount_kes > 0),
  currency text NOT NULL DEFAULT 'KES' CHECK (currency = 'KES'),
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','initialized','paid_pending_identity','active','failed','cancelled','refunded','expired')),
  paystack_reference text UNIQUE,
  paystack_transaction_id text UNIQUE,
  paystack_customer_code text,
  paystack_authorization_code text,
  paystack_subscription_code text,
  checkout_url text,
  metadata jsonb NOT NULL DEFAULT '{}',
  reserved_until timestamptz NOT NULL DEFAULT (now() + interval '30 minutes'),
  paid_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS badge_purchase_orders_user_idx
  ON public.badge_purchase_orders(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS badge_purchase_orders_status_idx
  ON public.badge_purchase_orders(status, created_at);

CREATE UNIQUE INDEX IF NOT EXISTS badge_one_active_or_pending_permanent
  ON public.badge_purchase_orders(user_id)
  WHERE plan = 'permanent' AND status IN ('pending','initialized','paid_pending_identity','active');

CREATE TABLE IF NOT EXISTS public.badge_subscriptions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  order_id uuid NOT NULL REFERENCES public.badge_purchase_orders(id) ON DELETE CASCADE,
  paystack_subscription_code text UNIQUE,
  paystack_customer_code text,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','active','past_due','cancelled','expired')),
  renewal_channel text NOT NULL DEFAULT 'card' CHECK (renewal_channel IN ('card','mpesa_manual')),
  current_period_start timestamptz,
  current_period_end timestamptz,
  cancel_at_period_end boolean NOT NULL DEFAULT false,
  last_charge_at timestamptz,
  next_payment_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS badge_one_live_subscription_per_user
  ON public.badge_subscriptions(user_id)
  WHERE status IN ('pending','active','past_due');

CREATE TABLE IF NOT EXISTS public.creator_onboarding_reviews (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  purchase_order_id uuid NOT NULL REFERENCES public.badge_purchase_orders(id) ON DELETE CASCADE,
  status text NOT NULL DEFAULT 'not_started' CHECK (status IN ('not_started','in_progress','submitted','under_review','completed','rejected')),
  starts_at timestamptz,
  ends_at timestamptz,
  original_content_declared boolean NOT NULL DEFAULT false,
  watermark_free_declared boolean NOT NULL DEFAULT false,
  ai_generated_content_declared boolean NOT NULL DEFAULT false,
  ai_content_details text,
  portfolio_post_ids uuid[] NOT NULL DEFAULT '{}',
  reviewer_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  reviewer_notes text,
  completed_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (purchase_order_id)
);

CREATE TABLE IF NOT EXISTS public.badge_handle_change_requests (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  current_handle text NOT NULL,
  requested_handle text NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','approved','rejected','cancelled')),
  reviewer_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  reviewer_notes text,
  reviewed_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, requested_handle, status)
);

CREATE TABLE IF NOT EXISTS public.badge_admin_audit (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  actor_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  target_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  action text NOT NULL,
  entity_type text NOT NULL,
  entity_id uuid,
  details jsonb NOT NULL DEFAULT '{}',
  created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.verification_badges
  ADD COLUMN IF NOT EXISTS entitlement_type text NOT NULL DEFAULT 'legacy'
    CHECK (entitlement_type IN ('legacy','permanent','monthly','admin')),
  ADD COLUMN IF NOT EXISTS expires_at timestamptz,
  ADD COLUMN IF NOT EXISTS purchase_order_id uuid REFERENCES public.badge_purchase_orders(id) ON DELETE SET NULL;

-- Private identity document objects are intentionally not exposed by a public R2 URL.
-- Store only opaque object keys and SHA-256 digests in Postgres.

ALTER TABLE public.invite_win_campaigns ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.invite_win_attributions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.invite_win_winners ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.badge_identity_applications ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.badge_purchase_orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.badge_subscriptions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_onboarding_reviews ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.badge_handle_change_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.badge_admin_audit ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS invite_win_campaigns_public_read ON public.invite_win_campaigns;
CREATE POLICY invite_win_campaigns_public_read ON public.invite_win_campaigns
  FOR SELECT TO anon, authenticated USING (status IN ('published','completed'));
DROP POLICY IF EXISTS invite_win_campaigns_admin_all ON public.invite_win_campaigns;
CREATE POLICY invite_win_campaigns_admin_all ON public.invite_win_campaigns
  FOR ALL TO authenticated USING (public.is_platform_admin()) WITH CHECK (public.is_platform_admin());

DROP POLICY IF EXISTS invite_win_attributions_admin_read ON public.invite_win_attributions;
CREATE POLICY invite_win_attributions_admin_read ON public.invite_win_attributions
  FOR SELECT TO authenticated USING (public.is_platform_admin());
DROP POLICY IF EXISTS invite_win_winners_public_read ON public.invite_win_winners;
CREATE POLICY invite_win_winners_public_read ON public.invite_win_winners
  FOR SELECT TO anon, authenticated USING (payout_status IN ('approved','paid'));
DROP POLICY IF EXISTS invite_win_winners_admin_all ON public.invite_win_winners;
CREATE POLICY invite_win_winners_admin_all ON public.invite_win_winners
  FOR ALL TO authenticated USING (public.is_platform_admin()) WITH CHECK (public.is_platform_admin());

DROP POLICY IF EXISTS badge_identity_applications_owner_read ON public.badge_identity_applications;
CREATE POLICY badge_identity_applications_owner_read ON public.badge_identity_applications
  FOR SELECT TO authenticated USING (auth.uid() = user_id OR public.is_platform_admin());
DROP POLICY IF EXISTS badge_identity_applications_admin_update ON public.badge_identity_applications;
CREATE POLICY badge_identity_applications_admin_update ON public.badge_identity_applications
  FOR UPDATE TO authenticated USING (public.is_platform_admin()) WITH CHECK (public.is_platform_admin());

DROP POLICY IF EXISTS badge_purchase_orders_owner_read ON public.badge_purchase_orders;
CREATE POLICY badge_purchase_orders_owner_read ON public.badge_purchase_orders
  FOR SELECT TO authenticated USING (auth.uid() = user_id OR public.is_platform_admin());
DROP POLICY IF EXISTS badge_subscriptions_owner_read ON public.badge_subscriptions;
CREATE POLICY badge_subscriptions_owner_read ON public.badge_subscriptions
  FOR SELECT TO authenticated USING (auth.uid() = user_id OR public.is_platform_admin());
DROP POLICY IF EXISTS creator_onboarding_reviews_owner_read ON public.creator_onboarding_reviews;
CREATE POLICY creator_onboarding_reviews_owner_read ON public.creator_onboarding_reviews
  FOR SELECT TO authenticated USING (auth.uid() = user_id OR public.is_platform_admin());
DROP POLICY IF EXISTS creator_onboarding_reviews_owner_update ON public.creator_onboarding_reviews;
CREATE POLICY creator_onboarding_reviews_owner_update ON public.creator_onboarding_reviews
  FOR UPDATE TO authenticated USING (auth.uid() = user_id AND status IN ('not_started','in_progress'))
  WITH CHECK (auth.uid() = user_id AND status IN ('not_started','in_progress'));
DROP POLICY IF EXISTS badge_handle_change_owner_read ON public.badge_handle_change_requests;
CREATE POLICY badge_handle_change_owner_read ON public.badge_handle_change_requests
  FOR SELECT TO authenticated USING (auth.uid() = user_id OR public.is_platform_admin());
DROP POLICY IF EXISTS badge_admin_audit_admin_read ON public.badge_admin_audit;
CREATE POLICY badge_admin_audit_admin_read ON public.badge_admin_audit
  FOR SELECT TO authenticated USING (public.is_platform_admin());

GRANT SELECT ON public.invite_win_campaigns, public.invite_win_winners TO anon, authenticated;
GRANT SELECT ON public.invite_win_attributions, public.badge_identity_applications,
  public.badge_purchase_orders, public.badge_subscriptions, public.creator_onboarding_reviews,
  public.badge_handle_change_requests, public.badge_admin_audit TO authenticated;
GRANT UPDATE ON public.badge_identity_applications TO authenticated;
GRANT UPDATE ON public.creator_onboarding_reviews TO authenticated;

CREATE OR REPLACE FUNCTION public.invite_win_get_dashboard()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_campaign public.invite_win_campaigns%ROWTYPE;
  v_count integer := 0;
  v_rank integer;
  v_top jsonb := '[]'::jsonb;
  v_winners jsonb := '[]'::jsonb;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  SELECT * INTO v_campaign FROM public.invite_win_campaigns
  WHERE status = 'published' AND now() >= starts_at AND now() < ends_at
  ORDER BY starts_at DESC LIMIT 1;

  IF NOT FOUND THEN
    SELECT * INTO v_campaign FROM public.invite_win_campaigns
    WHERE status IN ('published','completed')
    ORDER BY starts_at DESC NULLS LAST LIMIT 1;
  END IF;

  IF v_campaign.id IS NULL THEN
    RETURN jsonb_build_object('campaign', null, 'referral_count', 0, 'target_referrals', 5, 'rank', null, 'qualified', false, 'leaderboard', '[]'::jsonb, 'winners', '[]'::jsonb);
  END IF;

  SELECT count(*) INTO v_count
  FROM public.invite_win_attributions
  WHERE campaign_id = v_campaign.id AND inviter_user_id = v_uid
    AND status = 'registered' AND credited_at IS NOT NULL;

  WITH counts AS (
    SELECT a.inviter_user_id user_id, count(*)::integer referrals
    FROM public.invite_win_attributions a
    WHERE a.campaign_id = v_campaign.id AND a.status = 'registered' AND a.credited_at IS NOT NULL
    GROUP BY a.inviter_user_id
  ), ranked AS (
    SELECT c.user_id, c.referrals, rank() OVER (ORDER BY c.referrals DESC) competition_rank
    FROM counts c
    WHERE c.referrals >= 5
  )
  SELECT competition_rank INTO v_rank FROM ranked WHERE user_id = v_uid;

  WITH counts AS (
    SELECT a.inviter_user_id user_id, count(*)::integer referrals
    FROM public.invite_win_attributions a
    WHERE a.campaign_id = v_campaign.id AND a.status = 'registered' AND a.credited_at IS NOT NULL
    GROUP BY a.inviter_user_id
  ), ranked AS (
    SELECT c.user_id, c.referrals, rank() OVER (ORDER BY c.referrals DESC) competition_rank
    FROM counts c WHERE c.referrals >= 5
  )
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'user_id', r.user_id, 'username', p.username,
    'display_name', COALESCE(NULLIF(p.display_name,''),p.username,'BanterLore creator'),
    'avatar_url', p.avatar_url, 'referrals', r.referrals,
    'rank', r.competition_rank
  ) ORDER BY r.competition_rank, r.user_id), '[]'::jsonb)
  INTO v_top
  FROM (SELECT * FROM ranked ORDER BY competition_rank, user_id LIMIT 100) r
  LEFT JOIN public.profiles p ON p.user_id = r.user_id;

  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'user_id', w.user_id, 'rank', w.competition_rank,
    'referrals', w.referrals_count, 'prize_kes', w.prize_amount_kes,
    'payout_status', w.payout_status
  ) ORDER BY w.competition_rank, w.user_id), '[]'::jsonb)
  INTO v_winners
  FROM public.invite_win_winners w WHERE w.campaign_id = v_campaign.id
    AND w.payout_status IN ('approved','paid');

  RETURN jsonb_build_object(
    'campaign', jsonb_build_object(
      'id', v_campaign.id, 'name', v_campaign.name, 'status', v_campaign.status,
      'starts_at', v_campaign.starts_at, 'ends_at', v_campaign.ends_at,
      'duration_days', v_campaign.duration_days, 'referral_target', v_campaign.referral_target,
      'prize_pool_kes', v_campaign.prize_pool_kes, 'prizes', v_campaign.prizes
    ),
    'referral_count', v_count, 'target_referrals', 5,
    'qualified', v_count >= 5, 'rank', v_rank,
    'leaderboard', v_top, 'winners', v_winners
  );
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_create_campaign(
  p_name text DEFAULT 'BanterLore Invite & Win',
  p_starts_at timestamptz DEFAULT NULL
)
RETURNS uuid
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_id uuid;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE = '42501';
  END IF;
  IF EXISTS (SELECT 1 FROM public.invite_win_campaigns WHERE status = 'published') THEN
    RAISE EXCEPTION 'A published Invite & Win campaign already exists';
  END IF;
  INSERT INTO public.invite_win_campaigns(name, status, starts_at, ends_at, published_by, created_by)
  VALUES (COALESCE(NULLIF(trim(p_name),''),'BanterLore Invite & Win'),
          CASE WHEN p_starts_at IS NULL THEN 'draft' ELSE 'published' END,
          p_starts_at, CASE WHEN p_starts_at IS NULL THEN NULL ELSE p_starts_at + interval '60 days' END,
          CASE WHEN p_starts_at IS NULL THEN NULL ELSE auth.uid() END, auth.uid())
  RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_capture_install(
  p_inviter_user_id uuid,
  p_device_hash text,
  p_install_begin_at timestamptz,
  p_referrer_click_at timestamptz,
  p_integrity_verdict text,
  p_app_recognition_verdict text,
  p_licensing_verdict text,
  p_source text DEFAULT 'play_install_referrer',
  p_ip_hash text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_campaign public.invite_win_campaigns%ROWTYPE; v_id uuid;
BEGIN
  IF auth.role() <> 'service_role' THEN
    RAISE EXCEPTION 'Service role required' USING ERRCODE = '42501';
  END IF;
  IF p_inviter_user_id IS NULL OR p_device_hash IS NULL OR length(p_device_hash) <> 64 THEN
    RETURN jsonb_build_object('success',false,'status','invalid_attribution');
  END IF;
  IF p_integrity_verdict NOT IN ('MEETS_DEVICE_INTEGRITY','MEETS_BASIC_INTEGRITY','MEETS_STRONG_INTEGRITY')
     OR p_app_recognition_verdict <> 'PLAY_RECOGNIZED' OR p_licensing_verdict <> 'LICENSED' THEN
    RETURN jsonb_build_object('success',false,'status','integrity_rejected');
  END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns
  WHERE status='published' AND now() >= starts_at AND now() < ends_at
  ORDER BY starts_at DESC LIMIT 1;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'status','no_active_campaign'); END IF;
  IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE user_id=p_inviter_user_id) THEN
    RETURN jsonb_build_object('success',false,'status','invalid_inviter');
  END IF;
  IF EXISTS (SELECT 1 FROM public.profiles WHERE user_id=p_inviter_user_id AND device_hash=p_device_hash) THEN
    RETURN jsonb_build_object('success',false,'status','self_referral');
  END IF;
  INSERT INTO public.invite_win_attributions(
    campaign_id,inviter_user_id,device_hash,install_begin_at,referrer_click_at,
    integrity_verdict,app_recognition_verdict,licensing_verdict,source,ip_hash,status
  ) VALUES (
    v_campaign.id,p_inviter_user_id,p_device_hash,p_install_begin_at,p_referrer_click_at,
    p_integrity_verdict,p_app_recognition_verdict,p_licensing_verdict,
    COALESCE(NULLIF(p_source,''),'play_install_referrer'),p_ip_hash,'installed'
  ) ON CONFLICT (device_hash) DO NOTHING RETURNING id INTO v_id;
  IF v_id IS NULL THEN
    RETURN jsonb_build_object('success',false,'status','device_already_attributed');
  END IF;
  RETURN jsonb_build_object('success',true,'status','install_attributed','attribution_id',v_id,'campaign_id',v_campaign.id);
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_complete_registration(
  p_user_id uuid,
  p_device_hash text,
  p_integrity_verdict text,
  p_app_recognition_verdict text,
  p_licensing_verdict text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_attr public.invite_win_attributions%ROWTYPE; v_created timestamptz;
BEGIN
  IF auth.role() <> 'service_role' THEN
    RAISE EXCEPTION 'Service role required' USING ERRCODE = '42501';
  END IF;
  IF p_user_id IS NULL OR p_device_hash IS NULL OR length(p_device_hash) <> 64 THEN
    RETURN jsonb_build_object('success',false,'status','invalid_registration');
  END IF;
  SELECT * INTO v_attr FROM public.invite_win_attributions
  WHERE device_hash=p_device_hash FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'status','no_matching_install'); END IF;
  IF v_attr.status='registered' THEN
    IF v_attr.invitee_user_id=p_user_id THEN
      RETURN jsonb_build_object('success',true,'status','already_credited','credited',true);
    END IF;
    RETURN jsonb_build_object('success',false,'status','device_already_used');
  END IF;
  IF v_attr.status <> 'installed' OR v_attr.inviter_user_id=p_user_id THEN
    RETURN jsonb_build_object('success',false,'status','ineligible_attribution');
  END IF;
  IF p_integrity_verdict NOT IN ('MEETS_DEVICE_INTEGRITY','MEETS_BASIC_INTEGRITY','MEETS_STRONG_INTEGRITY')
     OR p_app_recognition_verdict <> 'PLAY_RECOGNIZED' OR p_licensing_verdict <> 'LICENSED' THEN
    RETURN jsonb_build_object('success',false,'status','integrity_rejected');
  END IF;
  SELECT created_at INTO v_created FROM auth.users WHERE id=p_user_id;
  IF v_created IS NULL OR v_created < (SELECT starts_at FROM public.invite_win_campaigns WHERE id=v_attr.campaign_id) THEN
    UPDATE public.invite_win_attributions SET status='rejected', rejection_reason='Account existed before campaign', updated_at=now()
    WHERE id=v_attr.id;
    RETURN jsonb_build_object('success',false,'status','account_not_new');
  END IF;
  IF EXISTS (SELECT 1 FROM public.invite_win_attributions WHERE campaign_id=v_attr.campaign_id AND invitee_user_id=p_user_id) THEN
    UPDATE public.invite_win_attributions SET status='rejected', rejection_reason='Account already attributed', updated_at=now()
    WHERE id=v_attr.id;
    RETURN jsonb_build_object('success',false,'status','account_already_counted');
  END IF;
  UPDATE public.invite_win_attributions
  SET invitee_user_id=p_user_id,status='registered',registered_at=now(),credited_at=now(),
      integrity_verdict=p_integrity_verdict,app_recognition_verdict=p_app_recognition_verdict,
      licensing_verdict=p_licensing_verdict,updated_at=now()
  WHERE id=v_attr.id;
  RETURN jsonb_build_object('success',true,'status','referral_credited','credited',true,'inviter_user_id',v_attr.inviter_user_id);
END;
$$;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_uid uuid := auth.uid(); v_dob date; v_order uuid; v_count integer;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_plan NOT IN ('permanent','monthly') THEN RAISE EXCEPTION 'Invalid badge plan'; END IF;
  SELECT date_of_birth INTO v_dob FROM public.profiles WHERE user_id=v_uid;
  IF v_dob IS NULL OR v_dob > (current_date - interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification badge purchases are available only to people aged 18 or older. Add and verify your date of birth first.');
  END IF;
  IF EXISTS (SELECT 1 FROM public.badge_identity_applications WHERE user_id=v_uid AND status='approved') THEN
    -- Approved identity remains valid for subsequent plan checkout.
    NULL;
  END IF;
  IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active.');
  END IF;
  IF p_plan='permanent' THEN
    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND status IN ('paid_pending_identity','active');
    IF v_count >= 500 THEN RETURN jsonb_build_object('success',false,'error','All 500 permanent verification badges have been sold.'); END IF;
    IF EXISTS (SELECT 1 FROM public.badge_purchase_orders WHERE user_id=v_uid AND plan='permanent' AND status IN ('pending','initialized','paid_pending_identity','active') AND reserved_until>now()) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge checkout in progress.');
    END IF;
  ELSE
    IF EXISTS (SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status IN ('pending','active','past_due')) THEN
      RETURN jsonb_build_object('success',false,'error','You already have an active or pending monthly badge subscription.');
    END IF;
  END IF;
  INSERT INTO public.badge_purchase_orders(user_id,plan,amount_kes,currency,status,reserved_until)
  VALUES(v_uid,p_plan,CASE WHEN p_plan='permanent' THEN 500 ELSE 500 END,'KES','pending',now()+interval '30 minutes')
  RETURNING id INTO v_order;
  RETURN jsonb_build_object('success',true,'order_id',v_order,'plan',p_plan,'amount_kes',500,'currency','KES');
END;
$$;

CREATE OR REPLACE FUNCTION public.badge_apply_verified_payment(
  p_order_id uuid,
  p_paystack_reference text,
  p_paystack_transaction_id text,
  p_customer_code text DEFAULT NULL,
  p_authorization_code text DEFAULT NULL,
  p_subscription_code text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_order public.badge_purchase_orders%ROWTYPE; v_application_status text;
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
  UPDATE public.badge_purchase_orders SET
    status='paid_pending_identity',paystack_reference=p_paystack_reference,
    paystack_transaction_id=p_paystack_transaction_id,paystack_customer_code=p_customer_code,
    paystack_authorization_code=p_authorization_code,paystack_subscription_code=p_subscription_code,
    paid_at=now(),updated_at=now()
  WHERE id=p_order_id;
  IF v_order.plan='monthly' THEN
    INSERT INTO public.badge_subscriptions(user_id,order_id,paystack_subscription_code,paystack_customer_code,status,renewal_channel,current_period_start,current_period_end)
    VALUES(v_order.user_id,p_order_id,p_subscription_code,p_customer_code,'pending','card',now(),now()+interval '1 month')
    ON CONFLICT DO NOTHING;
  ELSE
    INSERT INTO public.creator_onboarding_reviews(user_id,purchase_order_id,status,starts_at,ends_at)
    VALUES(v_order.user_id,p_order_id,'not_started',now(),now()+interval '30 days')
    ON CONFLICT (purchase_order_id) DO NOTHING;
  END IF;
  SELECT status INTO v_application_status FROM public.badge_identity_applications
  WHERE user_id=v_order.user_id ORDER BY submitted_at DESC LIMIT 1;
  RETURN jsonb_build_object('success',true,'status','paid_pending_identity','identity_status',COALESCE(v_application_status,'not_submitted'));
END;
$$;

CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(
  p_application_id uuid,
  p_decision text,
  p_notes text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_app public.badge_identity_applications%ROWTYPE; v_order public.badge_purchase_orders%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN RAISE EXCEPTION 'Invalid review decision'; END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Identity application not found'; END IF;
  UPDATE public.badge_identity_applications
  SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,jsonb_build_object('notes',p_notes));
  IF p_decision='approved' THEN
    SELECT * INTO v_order FROM public.badge_purchase_orders
    WHERE user_id=v_app.user_id AND status='paid_pending_identity'
    ORDER BY paid_at DESC LIMIT 1 FOR UPDATE;
    IF FOUND THEN
      IF v_order.plan='permanent' THEN
        INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
        VALUES(v_app.user_id,'verified',auth.uid(),now(),true,'Permanent paid verification; identity approved','permanent',NULL,v_order.id)
        ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=auth.uid(),granted_at=now(),meets_criteria=true,notes='Permanent paid verification; identity approved',entitlement_type='permanent',expires_at=NULL,purchase_order_id=v_order.id;
      ELSE
        INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
        VALUES(v_app.user_id,'verified',auth.uid(),now(),true,'Monthly paid verification; identity approved','monthly',now()+interval '1 month',v_order.id)
        ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=auth.uid(),granted_at=now(),meets_criteria=true,notes='Monthly paid verification; identity approved',entitlement_type='monthly',expires_at=now()+interval '1 month',purchase_order_id=v_order.id;
      END IF;
      UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=v_order.id;
      IF v_order.plan='monthly' THEN
        UPDATE public.badge_subscriptions SET status='active',current_period_start=now(),current_period_end=now()+interval '1 month',updated_at=now()
        WHERE order_id=v_order.id;
      END IF;
    END IF;
  END IF;
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision);
END;
$$;

-- Handle locks are enforced in the database, not just in the UI.
CREATE OR REPLACE FUNCTION public.enforce_badge_handle_lock()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF NEW.username IS DISTINCT FROM OLD.username THEN
    IF EXISTS (
      SELECT 1 FROM public.badge_subscriptions s
      WHERE s.user_id=OLD.user_id AND s.status='active' AND s.current_period_end>now()
    ) THEN
      RAISE EXCEPTION 'Your handle is locked while your monthly verification subscription is active.' USING ERRCODE='42501';
    END IF;
    IF EXISTS (
      SELECT 1 FROM public.verification_badges b
      WHERE b.user_id=OLD.user_id AND b.entitlement_type='permanent'
    ) AND current_setting('app.approved_badge_handle_change',true) IS DISTINCT FROM 'on' THEN
      RAISE EXCEPTION 'Permanent verification handle changes require supervised approval.' USING ERRCODE='42501';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_enforce_badge_handle_lock ON public.profiles;
CREATE TRIGGER trg_enforce_badge_handle_lock
BEFORE UPDATE OF username ON public.profiles
FOR EACH ROW EXECUTE FUNCTION public.enforce_badge_handle_lock();

-- Retire legacy invite write/claim entry points. Historical tables and records remain untouched.
REVOKE ALL ON FUNCTION public.record_device_invite_install(text,text) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.record_invite(uuid,uuid,text,text) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.get_invite_status(uuid) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.apply_verified_identity(uuid,text,text,text,jsonb,numeric,text) FROM PUBLIC, anon, authenticated;

REVOKE ALL ON FUNCTION public.invite_win_get_dashboard() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_get_dashboard() TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_create_campaign(text,timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_create_campaign(text,timestamptz) TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_capture_install(uuid,text,timestamptz,timestamptz,text,text,text,text,text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_capture_install(uuid,text,timestamptz,timestamptz,text,text,text,text,text) TO service_role;
REVOKE ALL ON FUNCTION public.invite_win_complete_registration(uuid,text,text,text,text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_complete_registration(uuid,text,text,text,text) TO service_role;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text) TO authenticated;
REVOKE ALL ON FUNCTION public.badge_apply_verified_payment(uuid,text,text,text,text,text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.badge_apply_verified_payment(uuid,text,text,text,text,text) TO service_role;
REVOKE ALL ON FUNCTION public.badge_admin_review_identity(uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_identity(uuid,text,text) TO authenticated;

COMMIT;
