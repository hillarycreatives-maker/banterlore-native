BEGIN;

CREATE OR REPLACE FUNCTION public.get_creator_monetizable_view_count()
RETURNS TABLE(
  is_eligible boolean,
  organic_views_90d bigint,
  lifetime_followers bigint,
  subscribers_30d bigint,
  subscribers_90d bigint,
  monetizable_views bigint
)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_metrics record;
  v_permanent boolean:=false;
  v_paid bigint:=0;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_metrics FROM public.badge_get_standard_monetization_metrics(v_uid);
  SELECT EXISTS(
    SELECT 1 FROM public.creator_monetization_entitlements e
    WHERE e.user_id=v_uid AND e.pathway='permanent_verification'
      AND e.status<>'revoked' AND now()>=e.unlocks_at
  ) INTO v_permanent;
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
    (v_permanent AND public.creator_is_monetized(v_uid)) OR COALESCE(v_metrics.standard_eligible,false),
    v_metrics.organic_views_90d,v_metrics.lifetime_followers,
    v_metrics.subscribers_30d,v_metrics.subscribers_90d,
    CASE WHEN (v_permanent AND public.creator_is_monetized(v_uid))
      OR COALESCE(v_metrics.standard_eligible,false) THEN v_paid ELSE NULL END;
END;
$$;
REVOKE ALL ON FUNCTION public.get_creator_monetizable_view_count() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.get_creator_monetizable_view_count() TO authenticated,service_role;

CREATE OR REPLACE FUNCTION public.creator_submit_monetization_application(p_notes text DEFAULT NULL)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_uid uuid:=auth.uid();
  v_ent public.creator_monetization_entitlements%ROWTYPE;
  v_metrics record;
  v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_ent FROM public.creator_monetization_entitlements
  WHERE user_id=v_uid AND pathway='permanent_verification' AND status<>'revoked';
  IF FOUND THEN
    IF now()<v_ent.unlocks_at THEN
      RETURN jsonb_build_object('success',false,'pathway','permanent_verification','status','waiting',
        'unlocks_at',v_ent.unlocks_at,'error','Your guaranteed monetization access unlocks after the 30-day waiting period.');
    END IF;
    IF NOT public.creator_is_monetized(v_uid) THEN
      RETURN jsonb_build_object('success',false,'pathway','permanent_verification','status','security_hold',
        'error','Your account requires a security or legal review before monetization can activate.');
    END IF;
    RETURN jsonb_build_object('success',true,'pathway','permanent_verification','status','approved','monetization_unlocked',true);
  END IF;
  IF EXISTS(SELECT 1 FROM public.creator_monetization_applications
    WHERE user_id=v_uid AND status='approved' AND pathway='standard_eligibility') THEN
    RETURN jsonb_build_object('success',true,'pathway','standard_eligibility','status','approved','monetization_unlocked',true);
  END IF;
  SELECT * INTO v_metrics FROM public.badge_get_standard_monetization_metrics(v_uid);
  IF NOT COALESCE(v_metrics.standard_eligible,false) THEN
    RETURN jsonb_build_object('success',false,'error','Standard eligibility requires 100,000 organic views in 90 days, 5,000 lifetime followers and 50 subscribers in 90 days');
  END IF;
  INSERT INTO public.creator_monetization_applications(user_id,pathway,status,eligibility_snapshot,applicant_notes)
  VALUES(v_uid,'standard_eligibility','pending',
    jsonb_build_object('organic_views_90d',v_metrics.organic_views_90d,
      'lifetime_followers',v_metrics.lifetime_followers,
      'subscribers_30d',v_metrics.subscribers_30d,
      'subscribers_90d',v_metrics.subscribers_90d),
    NULLIF(trim(COALESCE(p_notes,'')),''))
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'application_id',v_id,'pathway','standard_eligibility','status','pending');
EXCEPTION WHEN unique_violation THEN
  RETURN jsonb_build_object('success',false,'error','You already have a monetization application awaiting review');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_submit_monetization_application(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_submit_monetization_application(text) TO authenticated;

COMMIT;
