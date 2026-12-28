BEGIN;

CREATE OR REPLACE FUNCTION public.badge_get_standard_monetization_metrics(p_user_id uuid)
RETURNS TABLE(
  organic_views_90d bigint,
  lifetime_followers bigint,
  subscribers_30d bigint,
  subscribers_90d bigint,
  standard_eligible boolean
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path=''
AS $function$
  WITH owned_content AS (
    SELECT up.id FROM public.user_posts up WHERE up.user_id=p_user_id
    UNION
    SELECT ps.id FROM public.posted_songs ps WHERE ps.user_id=p_user_id
  ),
  organic AS (
    SELECT COUNT(*) FILTER (
      WHERE pv.is_boosted IS FALSE
        AND pv.viewer_id IS NOT NULL
        AND pv.created_at>=now()-interval '90 days'
    )::bigint AS total
    FROM public.post_views pv
    WHERE pv.post_id IN (SELECT id FROM owned_content)
  ),
  followers AS (
    SELECT COUNT(*)::bigint AS total
    FROM public.follows f WHERE f.following_id=p_user_id
  ),
  subscribers AS (
    SELECT
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '30 days')::bigint AS total_30d,
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '90 days')::bigint AS total_90d
    FROM public.subscriptions s WHERE s.subscribed_to_id=p_user_id
  )
  SELECT o.total,f.total,s.total_30d,s.total_90d,
    (o.total>=100000 AND f.total>=5000 AND s.total_90d>=50)
  FROM organic o CROSS JOIN followers f CROSS JOIN subscribers s;
$function$;
REVOKE ALL ON FUNCTION public.badge_get_standard_monetization_metrics(uuid) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.badge_get_standard_monetization_metrics(uuid) TO service_role;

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
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_metrics record;
  v_has_permanent boolean;
  v_permanent_complete boolean;
  v_paid bigint;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_metrics FROM public.badge_get_standard_monetization_metrics(v_uid);
  SELECT EXISTS(SELECT 1 FROM public.verification_badges b
    WHERE b.user_id=v_uid AND b.entitlement_type='permanent')
  INTO v_has_permanent;
  SELECT EXISTS(
    SELECT 1 FROM public.creator_onboarding_reviews r
    WHERE r.user_id=v_uid AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL
  ) INTO v_permanent_complete;
  SELECT COUNT(*)::bigint INTO v_paid
  FROM (
    SELECT v.content_id,
      COALESCE(v.viewer_id::text,v.device_id,'anonymous') AS viewer_key,
      date_bin(interval '30 minutes',v.created_at,timestamptz '2000-01-01 00:00:00+00') AS repeat_window
    FROM public.video_view_events v
    WHERE v.owner_id=v_uid AND v.watch_seconds>=30 AND v.is_boosted IS FALSE
      AND (v.viewer_id IS NOT NULL OR v.device_id IS NOT NULL)
    GROUP BY v.content_id,COALESCE(v.viewer_id::text,v.device_id,'anonymous'),
      date_bin(interval '30 minutes',v.created_at,timestamptz '2000-01-01 00:00:00+00')
  ) windows;
  RETURN QUERY SELECT
    CASE WHEN v_has_permanent THEN v_permanent_complete ELSE v_metrics.standard_eligible END,
    v_metrics.organic_views_90d,v_metrics.lifetime_followers,
    v_metrics.subscribers_30d,v_metrics.subscribers_90d,
    CASE WHEN (v_has_permanent AND v_permanent_complete)
      OR (NOT v_has_permanent AND v_metrics.standard_eligible) THEN v_paid ELSE NULL END;
END;
$$;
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
  v_has_permanent boolean;
  v_permanent_complete boolean;
  v_pathway text;
  v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF EXISTS(SELECT 1 FROM public.creator_monetization_applications m
    WHERE m.user_id=v_uid AND m.status='approved') THEN
    RETURN jsonb_build_object('success',false,'error','Your monetization application has already been approved');
  END IF;
  SELECT EXISTS(SELECT 1 FROM public.verification_badges b
    WHERE b.user_id=v_uid AND b.entitlement_type='permanent') INTO v_has_permanent;
  SELECT EXISTS(SELECT 1 FROM public.creator_onboarding_reviews r
    WHERE r.user_id=v_uid AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL)
    INTO v_permanent_complete;
  SELECT * INTO v_metrics FROM public.badge_get_standard_monetization_metrics(v_uid);

  IF v_has_permanent THEN
    IF NOT v_permanent_complete THEN
      RETURN jsonb_build_object('success',false,'error','Complete the permanent creator 30-day content assessment and administrator review before applying for monetization');
    END IF;
    v_pathway:='permanent_assessment';
  ELSE
    IF NOT v_metrics.standard_eligible THEN
      RETURN jsonb_build_object('success',false,'error','Standard eligibility requires 100,000 organic views in 90 days, 5,000 lifetime followers and 50 subscribers in 90 days');
    END IF;
    v_pathway:='standard_eligibility';
  END IF;

  INSERT INTO public.creator_monetization_applications(
    user_id,pathway,status,eligibility_snapshot,applicant_notes
  ) VALUES(
    v_uid,v_pathway,'pending',
    jsonb_build_object('organic_views_90d',v_metrics.organic_views_90d,
      'lifetime_followers',v_metrics.lifetime_followers,
      'subscribers_30d',v_metrics.subscribers_30d,
      'subscribers_90d',v_metrics.subscribers_90d),
    NULLIF(trim(COALESCE(p_notes,'')),'')
  ) RETURNING id INTO v_id;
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
DECLARE v_app public.creator_monetization_applications%ROWTYPE;v_metrics record;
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
    IF EXISTS(SELECT 1 FROM public.verification_badges b
      WHERE b.user_id=v_app.user_id AND b.entitlement_type='permanent')
      AND v_app.pathway<>'permanent_assessment' THEN
      RAISE EXCEPTION 'Permanent identity-verified creators must complete the permanent assessment pathway';
    END IF;
    IF v_app.pathway='permanent_assessment' THEN
      IF NOT EXISTS(
        SELECT 1 FROM public.verification_badges b
        JOIN public.creator_onboarding_reviews r ON r.user_id=b.user_id
        WHERE b.user_id=v_app.user_id AND b.entitlement_type='permanent'
          AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL
      ) THEN RAISE EXCEPTION 'Permanent creator assessment is not complete'; END IF;
    ELSE
      SELECT * INTO v_metrics FROM public.badge_get_standard_monetization_metrics(v_app.user_id);
      IF NOT COALESCE(v_metrics.standard_eligible,false) THEN
        RAISE EXCEPTION 'Standard monetization eligibility is no longer met';
      END IF;
    END IF;
  END IF;
  UPDATE public.creator_monetization_applications
  SET status=p_decision,reviewer_id=auth.uid(),
      reviewer_notes=NULLIF(trim(COALESCE(p_notes,'')),''),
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
 
CREATE OR REPLACE FUNCTION public.creator_is_monetized(p_user_id uuid DEFAULT auth.uid())
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF p_user_id IS NULL OR (
    COALESCE(auth.role(),'')<>'service_role'
    AND (auth.uid() IS NULL OR (p_user_id IS DISTINCT FROM auth.uid() AND NOT public.is_platform_admin()))
  ) THEN
    RAISE EXCEPTION 'Not authorized to inspect this creator monetization status' USING ERRCODE='42501';
  END IF;
  RETURN EXISTS(
    SELECT 1 FROM public.creator_monetization_applications m
    WHERE m.user_id=p_user_id AND m.status='approved'
  );
END;
$$;
REVOKE ALL ON FUNCTION public.creator_is_monetized(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_is_monetized(uuid) TO authenticated,service_role;

COMMIT;
