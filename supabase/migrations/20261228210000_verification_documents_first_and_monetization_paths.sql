BEGIN;

ALTER TABLE public.badge_identity_applications
  ADD COLUMN IF NOT EXISTS requested_plan text
    CHECK (requested_plan IS NULL OR requested_plan IN ('permanent','monthly'));

ALTER TABLE public.badge_pricing_settings
  ADD COLUMN IF NOT EXISTS permanent_enabled boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS permanent_inventory_limit integer NOT NULL DEFAULT 1000
    CHECK (permanent_inventory_limit > 0);

DO $$
DECLARE c record;
BEGIN
  FOR c IN
    SELECT conname FROM pg_constraint
    WHERE conrelid='public.badge_pricing_settings'::regclass
      AND contype='c'
      AND pg_get_constraintdef(oid) ILIKE '%permanent_price_kes%'
  LOOP
    EXECUTE format('ALTER TABLE public.badge_pricing_settings DROP CONSTRAINT %I', c.conname);
  END LOOP;
END;
$$;

ALTER TABLE public.badge_pricing_settings
  ADD CONSTRAINT badge_pricing_settings_permanent_price_positive
  CHECK (permanent_price_kes > 0 AND permanent_price_kes <= 100000);

UPDATE public.badge_identity_applications a
SET requested_plan = COALESCE(
  (SELECT o.plan FROM public.badge_purchase_orders o
   WHERE o.user_id=a.user_id ORDER BY o.paid_at DESC NULLS LAST, o.created_at DESC LIMIT 1),
  'permanent'
)
WHERE a.requested_plan IS NULL
  AND a.status='approved';

REVOKE SELECT ON public.badge_identity_applications FROM anon, authenticated;
GRANT SELECT (id,user_id,status,requested_plan,payment_name_match,reviewer_notes,submitted_at,reviewed_at,updated_at)
  ON public.badge_identity_applications TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_normalize_legal_username(p_legal_name text)
RETURNS text
LANGUAGE sql
IMMUTABLE
SET search_path=''
AS $$
  SELECT lower(regexp_replace(trim(COALESCE(p_legal_name,'')), '[^A-Za-z0-9._]+', '', 'g'));
$$;

DROP FUNCTION IF EXISTS public.badge_submit_identity_application(text,date,text,text,text,text);

CREATE FUNCTION public.badge_submit_identity_application(
  p_legal_name text,
  p_date_of_birth date,
  p_handle text,
  p_document_type text,
  p_document_key text,
  p_document_sha256 text,
  p_requested_plan text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_profile public.profiles%ROWTYPE;
  v_existing public.badge_identity_applications%ROWTYPE;
  v_id uuid;
  v_expected_username text;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_requested_plan NOT IN ('permanent','monthly') THEN RAISE EXCEPTION 'Choose a valid verification plan'; END IF;
  IF NULLIF(trim(COALESCE(p_legal_name,'')),'') IS NULL OR NULLIF(trim(COALESCE(p_handle,'')),'') IS NULL THEN
    RAISE EXCEPTION 'Full legal name and username are required';
  END IF;
  IF p_date_of_birth IS NULL OR p_date_of_birth>(current_date-interval '18 years')::date THEN
    RAISE EXCEPTION 'Identity verification is restricted to people aged 18 or older';
  END IF;
  IF p_document_type NOT IN ('national_id','passport','drivers_license') THEN RAISE EXCEPTION 'Invalid identity document type'; END IF;
  IF p_document_key NOT LIKE ('identity-documents/'||v_uid::text||'/%') OR p_document_key LIKE '%..%' THEN
    RAISE EXCEPTION 'Identity document key is not owned by this account';
  END IF;
  IF p_document_sha256 !~ '^[a-fA-F0-9]{64}$' THEN RAISE EXCEPTION 'Invalid document digest'; END IF;

  v_expected_username:=public.badge_normalize_legal_username(p_legal_name);
  IF length(v_expected_username)<3 OR length(v_expected_username)>30 THEN
    RAISE EXCEPTION 'Your legal name must produce a valid BanterLore username (3–30 letters, numbers, dots or underscores)';
  END IF;
  IF lower(trim(p_handle)) IS DISTINCT FROM v_expected_username THEN
    RAISE EXCEPTION 'Your BanterLore username must match the legal name on your identity document';
  END IF;

  SELECT * INTO v_profile FROM public.profiles WHERE user_id=v_uid FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Profile not found'; END IF;
  IF lower(COALESCE(v_profile.username,'')) IS DISTINCT FROM v_expected_username THEN
    RAISE EXCEPTION 'Update your username to the normalized legal name on your identity document before applying';
  END IF;
  IF v_profile.date_of_birth IS DISTINCT FROM p_date_of_birth THEN
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles SET date_of_birth=p_date_of_birth WHERE user_id=v_uid;
  END IF;

  SELECT * INTO v_existing FROM public.badge_identity_applications
  WHERE user_id=v_uid AND status IN ('pending','under_review','resubmission_required')
  ORDER BY submitted_at DESC LIMIT 1 FOR UPDATE;
  IF FOUND AND v_existing.status<>'resubmission_required' THEN
    RAISE EXCEPTION 'Your identity application is already awaiting review';
  END IF;

  IF FOUND THEN
    UPDATE public.badge_identity_applications
    SET legal_name=trim(p_legal_name),date_of_birth=p_date_of_birth,
        handle_at_submission=v_expected_username,requested_plan=p_requested_plan,
        payment_name=NULL,payment_name_match=false,payment_identity_verified_by_admin=false,
        id_document_type=p_document_type,id_document_key=p_document_key,
        id_document_sha256=lower(p_document_sha256),status='pending',
        reviewer_id=NULL,reviewer_notes=NULL,reviewed_at=NULL,
        submitted_at=now(),updated_at=now()
    WHERE id=v_existing.id RETURNING id INTO v_id;
  ELSE
    INSERT INTO public.badge_identity_applications(
      user_id,legal_name,date_of_birth,handle_at_submission,requested_plan,
      payment_name,payment_name_match,id_document_type,id_document_key,id_document_sha256,status
    ) VALUES(
      v_uid,trim(p_legal_name),p_date_of_birth,v_expected_username,p_requested_plan,
      NULL,false,p_document_type,p_document_key,lower(p_document_sha256),'pending'
    ) RETURNING id INTO v_id;
  END IF;

  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(v_uid,v_uid,'identity_application_submitted','badge_identity_application',v_id,
    jsonb_build_object('requested_plan',p_requested_plan,'document_type',p_document_type));
  RETURN jsonb_build_object('success',true,'application_id',v_id,'status','pending',
    'requested_plan',p_requested_plan,'review_sla_hours',24);
END;
$$;

REVOKE ALL ON FUNCTION public.badge_submit_identity_application(text,date,text,text,text,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_submit_identity_application(text,date,text,text,text,text,text) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(
  p_application_id uuid,p_decision text,p_notes text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_app public.badge_identity_applications%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN
    RAISE EXCEPTION 'Invalid identity review decision';
  END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND OR v_app.status NOT IN ('pending','under_review') THEN
    RAISE EXCEPTION 'Only pending identity applications can be reviewed';
  END IF;
  IF p_decision='approved' THEN
    IF v_app.requested_plan NOT IN ('permanent','monthly')
       OR public.badge_normalize_legal_username(v_app.legal_name) IS DISTINCT FROM lower(v_app.handle_at_submission) THEN
      RAISE EXCEPTION 'Identity name and submitted username do not match';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE user_id=v_app.user_id AND lower(username)=lower(v_app.handle_at_submission)) THEN
      RAISE EXCEPTION 'The submitted legal-name username no longer matches the profile';
    END IF;
  END IF;
  UPDATE public.badge_identity_applications
  SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=NULLIF(trim(COALESCE(p_notes,'')),''),
      reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  IF p_decision='approved' THEN
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles
    SET verified_legal_name=v_app.legal_name
    WHERE user_id=v_app.user_id;
  END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,
    jsonb_build_object('notes',p_notes,'requested_plan',v_app.requested_plan,'payment_required_after_approval',true));
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision,
    'badge_activated',false,'payment_required',p_decision='approved');
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_review_identity(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_identity(uuid,text,text) TO authenticated;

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
  v_monthly_enabled boolean;
  v_permanent_enabled boolean;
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
  IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active');
  END IF;
  IF p_plan='permanent' THEN
    SELECT permanent_price_kes,permanent_enabled,permanent_inventory_limit
    INTO v_price,v_permanent_enabled,v_inventory_limit
    FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_permanent_enabled,false) THEN
      RETURN jsonb_build_object('success',false,'error','Permanent verification is currently unavailable');
    END IF;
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
    SELECT monthly_price_kes,monthly_enabled INTO v_price,v_monthly_enabled
    FROM public.badge_pricing_settings WHERE id=true;
    IF NOT COALESCE(v_monthly_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Monthly verification is currently unavailable');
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
RETURNS jsonb
LANGUAGE sql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$ SELECT public.badge_create_purchase_order(p_plan,'card'); $$;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text) TO authenticated;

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
DECLARE v_reserved integer; v_sold integer;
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
  IF p_monthly_enabled AND (p_monthly_price_kes IS NULL OR p_monthly_price_kes<=0 OR p_monthly_price_kes>100000) THEN
    RAISE EXCEPTION 'Monthly badge price must be between KSh 1 and KSh 100,000';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
  SELECT count(*) FILTER (WHERE status IN ('paid_pending_identity','active')),
         count(*) FILTER (WHERE status IN ('pending','initialized') AND reserved_until>now())
  INTO v_sold,v_reserved
  FROM public.badge_purchase_orders WHERE plan='permanent';
  IF p_permanent_inventory_limit < COALESCE(v_sold,0)+COALESCE(v_reserved,0) THEN
    RAISE EXCEPTION 'Inventory limit cannot be lower than sold plus currently reserved badges';
  END IF;
  UPDATE public.badge_pricing_settings
  SET permanent_price_kes=round(p_permanent_price_kes,2),
      permanent_enabled=p_permanent_enabled,
      permanent_inventory_limit=p_permanent_inventory_limit,
      monthly_price_kes=CASE WHEN p_monthly_enabled THEN round(p_monthly_price_kes,2) ELSE NULL END,
      monthly_enabled=p_monthly_enabled,
      updated_by=auth.uid(),updated_at=now()
  WHERE id=true;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
  VALUES(auth.uid(),'verification_plans_configured','badge_pricing_settings',
    jsonb_build_object('permanent_price_kes',p_permanent_price_kes,'permanent_enabled',p_permanent_enabled,
      'permanent_inventory_limit',p_permanent_inventory_limit,'sold',v_sold,'reserved',v_reserved,
      'monthly_price_kes',CASE WHEN p_monthly_enabled THEN p_monthly_price_kes ELSE NULL END,
      'monthly_enabled',p_monthly_enabled));
  RETURN jsonb_build_object('success',true,'permanent_sold',v_sold,'permanent_reserved',v_reserved,
    'permanent_remaining',GREATEST(0,p_permanent_inventory_limit-v_sold-v_reserved));
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_configure_plans(numeric,boolean,integer,numeric,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_configure_plans(numeric,boolean,integer,numeric,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.enforce_badge_handle_lock()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF NEW.username IS DISTINCT FROM OLD.username THEN
    IF EXISTS (
      SELECT 1 FROM public.badge_identity_applications a
      WHERE a.user_id=OLD.user_id AND a.status='approved' AND a.requested_plan='permanent'
    ) OR EXISTS (
      SELECT 1 FROM public.verification_badges b
      WHERE b.user_id=OLD.user_id AND b.entitlement_type='permanent'
    ) THEN
      RAISE EXCEPTION 'Your legal-name username is permanently locked after permanent identity approval' USING ERRCODE='42501';
    END IF;
    IF EXISTS (
      SELECT 1 FROM public.badge_subscriptions s
      WHERE s.user_id=OLD.user_id AND s.status='active' AND s.current_period_end>now()
    ) THEN
      RAISE EXCEPTION 'Your username is locked while your monthly verification is active' USING ERRCODE='42501';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.enforce_profile_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public','pg_temp'
AS $function$
DECLARE
  v_old jsonb:=to_jsonb(OLD);
  v_new jsonb:=to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass()
     OR current_setting('app.bypass_profile_guard',true)='on' THEN
    RETURN NEW;
  END IF;
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501';
  END IF;
  IF public.is_platform_admin() THEN
    RETURN NEW;
  END IF;
  IF (v_new->>'id') IS DISTINCT FROM (v_old->>'id')
     OR (v_new->>'user_id') IS DISTINCT FROM (v_old->>'user_id')
     OR (v_new->>'created_at') IS DISTINCT FROM (v_old->>'created_at')
     OR (v_new->>'date_of_birth') IS DISTINCT FROM (v_old->>'date_of_birth')
     OR (v_new->>'is_verified') IS DISTINCT FROM (v_old->>'is_verified')
     OR (v_new->>'verified_legal_name') IS DISTINCT FROM (v_old->>'verified_legal_name')
     OR (v_new->>'verified_at') IS DISTINCT FROM (v_old->>'verified_at')
     OR (v_new->>'name_last_changed_at') IS DISTINCT FROM (v_old->>'name_last_changed_at')
     OR (v_new->>'device_token') IS DISTINCT FROM (v_old->>'device_token')
     OR (v_new->>'device_hash') IS DISTINCT FROM (v_old->>'device_hash') THEN
    RAISE EXCEPTION 'Protected profile identity or verification fields cannot be modified directly' USING ERRCODE='42501';
  END IF;
  RETURN NEW;
END;
$function$;

CREATE TABLE IF NOT EXISTS public.creator_monetization_applications (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  pathway text NOT NULL CHECK (pathway IN ('permanent_assessment','standard_eligibility')),
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','under_review','approved','rejected')),
  eligibility_snapshot jsonb NOT NULL DEFAULT '{}',
  applicant_notes text,
  reviewer_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  reviewer_notes text,
  submitted_at timestamptz NOT NULL DEFAULT now(),
  reviewed_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS creator_monetization_one_open_application
  ON public.creator_monetization_applications(user_id)
  WHERE status IN ('pending','under_review');
ALTER TABLE public.creator_monetization_applications ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS creator_monetization_owner_read ON public.creator_monetization_applications;
CREATE POLICY creator_monetization_owner_read ON public.creator_monetization_applications
  FOR SELECT TO authenticated USING (user_id=auth.uid() OR public.is_platform_admin());
GRANT SELECT (id,user_id,pathway,status,eligibility_snapshot,applicant_notes,reviewer_notes,submitted_at,reviewed_at)
  ON public.creator_monetization_applications TO authenticated;

DROP FUNCTION IF EXISTS public.get_creator_monetizable_view_count();
CREATE FUNCTION public.get_creator_monetizable_view_count()
RETURNS TABLE(
  is_eligible boolean,
  organic_views_90d bigint,
  lifetime_followers bigint,
  subscribers_30d bigint,
  subscribers_90d bigint,
  monetizable_views bigint
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path=''
AS $function$
  WITH identity AS (SELECT auth.uid() AS user_id),
  organic AS (
    SELECT COALESCE((SELECT gc.organic_views FROM public.get_creator_view_counts() gc),0)::bigint AS views
  ),
  followers AS (
    SELECT COUNT(*)::bigint AS total FROM public.follows f,identity i WHERE f.following_id=i.user_id
  ),
  subscribers AS (
    SELECT
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '30 days')::bigint AS total_30d,
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '90 days')::bigint AS total_90d
    FROM public.subscriptions s,identity i WHERE s.subscribed_to_id=i.user_id
  ),
  permanent_path AS (
    SELECT EXISTS(
      SELECT 1 FROM public.verification_badges b,identity i
      JOIN public.creator_onboarding_reviews r ON r.user_id=i.user_id
      WHERE b.user_id=i.user_id AND b.entitlement_type='permanent'
        AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL
    ) AS eligible
  ),
  metrics AS (
    SELECT o.views,f.total AS follower_total,s.total_30d,s.total_90d,p.eligible AS permanent_eligible
    FROM organic o CROSS JOIN followers f CROSS JOIN subscribers s CROSS JOIN permanent_path p
  ),
  paid AS (
    SELECT COUNT(*)::bigint AS total FROM (
      SELECT v.content_id,
        COALESCE(v.viewer_id::text,v.device_id,'anonymous') AS viewer_key,
        date_bin(interval '30 minutes',v.created_at,timestamptz '2000-01-01 00:00:00+00') AS repeat_window
      FROM public.video_view_events v,identity i
      WHERE v.owner_id=i.user_id AND v.watch_seconds>=30 AND v.is_boosted IS FALSE
        AND (v.viewer_id IS NOT NULL OR v.device_id IS NOT NULL)
      GROUP BY v.content_id,COALESCE(v.viewer_id::text,v.device_id,'anonymous'),
        date_bin(interval '30 minutes',v.created_at,timestamptz '2000-01-01 00:00:00+00')
    ) windows
  )
  SELECT
    (m.permanent_eligible OR (m.views>=100000 AND m.follower_total>=5000 AND m.total_90d>=50)),
    m.views,m.follower_total,m.total_30d,m.total_90d,
    CASE WHEN m.permanent_eligible OR (m.views>=100000 AND m.follower_total>=5000 AND m.total_90d>=50)
      THEN p.total ELSE NULL END
  FROM metrics m CROSS JOIN paid p;
$function$;
REVOKE ALL ON FUNCTION public.get_creator_monetizable_view_count() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.get_creator_monetizable_view_count() TO authenticated,service_role;

CREATE OR REPLACE FUNCTION public.creator_submit_monetization_application(p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_metrics record;
  v_permanent boolean;
  v_pathway text;
  v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_metrics FROM public.get_creator_monetizable_view_count();
  SELECT EXISTS(
    SELECT 1 FROM public.verification_badges b
    JOIN public.creator_onboarding_reviews r ON r.user_id=b.user_id
    WHERE b.user_id=v_uid AND b.entitlement_type='permanent'
      AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL
  ) INTO v_permanent;
  IF NOT COALESCE(v_metrics.is_eligible,false) THEN
    RETURN jsonb_build_object('success',false,'error','You have not met the requirements for either monetization pathway');
  END IF;
  v_pathway:=CASE WHEN v_permanent THEN 'permanent_assessment' ELSE 'standard_eligibility' END;
  INSERT INTO public.creator_monetization_applications(user_id,pathway,status,eligibility_snapshot,applicant_notes)
  VALUES(v_uid,v_pathway,'pending',jsonb_build_object(
    'organic_views_90d',v_metrics.organic_views_90d,
    'lifetime_followers',v_metrics.lifetime_followers,
    'subscribers_30d',v_metrics.subscribers_30d,
    'subscribers_90d',v_metrics.subscribers_90d
  ),NULLIF(trim(COALESCE(p_notes,'')),''))
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'application_id',v_id,'pathway',v_pathway,'status','pending');
EXCEPTION WHEN unique_violation THEN
  RETURN jsonb_build_object('success',false,'error','You already have a monetization application awaiting review');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_submit_monetization_application(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_submit_monetization_application(text) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_admin_review_monetization_application(
  p_application_id uuid,p_decision text,p_notes text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_app public.creator_monetization_applications%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  IF p_decision NOT IN ('approved','rejected') THEN RAISE EXCEPTION 'Invalid monetization decision'; END IF;
  SELECT * INTO v_app FROM public.creator_monetization_applications
  WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND OR v_app.status NOT IN ('pending','under_review') THEN
    RAISE EXCEPTION 'Only pending monetization applications can be reviewed';
  END IF;
  IF p_decision='approved' THEN
    IF v_app.pathway='permanent_assessment' THEN
      IF NOT EXISTS(
        SELECT 1 FROM public.verification_badges b
        JOIN public.creator_onboarding_reviews r ON r.user_id=b.user_id
        WHERE b.user_id=v_app.user_id AND b.entitlement_type='permanent'
          AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL
      ) THEN RAISE EXCEPTION 'Permanent creator assessment is not complete'; END IF;
    ELSE
      IF NOT EXISTS(
        SELECT 1 FROM public.get_creator_monetizable_view_count() m
        WHERE m.is_eligible
      ) THEN RAISE EXCEPTION 'Standard monetization eligibility is no longer met'; END IF;
    END IF;
  END IF;
  UPDATE public.creator_monetization_applications
  SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=NULLIF(trim(COALESCE(p_notes,'')),''),
      reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'monetization_'||p_decision,'creator_monetization_application',p_application_id,
    jsonb_build_object('pathway',v_app.pathway,'notes',p_notes));
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_review_monetization_application(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_monetization_application(uuid,text,text) TO authenticated;

COMMIT;
