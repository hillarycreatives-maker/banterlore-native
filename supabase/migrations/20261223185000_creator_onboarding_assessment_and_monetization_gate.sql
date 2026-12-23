BEGIN;
ALTER TABLE public.creator_onboarding_reviews
  ADD COLUMN IF NOT EXISTS submitted_at timestamptz,
  ADD COLUMN IF NOT EXISTS monetization_eligible_at timestamptz;

DROP FUNCTION IF EXISTS public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[]);
CREATE OR REPLACE FUNCTION public.creator_onboarding_update_progress(
  p_original_content_declared boolean,
  p_watermark_free_declared boolean,
  p_ai_generated_content_declared boolean,
  p_ai_content_details text DEFAULT NULL,
  p_portfolio_post_ids uuid[] DEFAULT '{}'::uuid[],
  p_submit boolean DEFAULT false
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_review public.creator_onboarding_reviews%ROWTYPE;v_status text;
BEGIN
  IF auth.uid() IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_review FROM public.creator_onboarding_reviews
  WHERE user_id=auth.uid() AND status IN ('not_started','in_progress')
  ORDER BY created_at DESC LIMIT 1 FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'No editable permanent-badge Creator Onboarding review was found'; END IF;
  IF v_review.ends_at IS NOT NULL AND v_review.ends_at<=now() THEN
    UPDATE public.creator_onboarding_reviews SET status='expired',updated_at=now() WHERE id=v_review.id;
    RETURN jsonb_build_object('success',false,'error','The 30-day Creator Onboarding period has expired');
  END IF;
  IF p_original_content_declared IS NULL OR p_watermark_free_declared IS NULL OR p_ai_generated_content_declared IS NULL THEN
    RAISE EXCEPTION 'All content declarations are required';
  END IF;
  IF p_ai_generated_content_declared AND NULLIF(trim(COALESCE(p_ai_content_details,'')),'') IS NULL THEN
    RAISE EXCEPTION 'Describe the AI-generated content and tools used';
  END IF;
  IF COALESCE(array_length(p_portfolio_post_ids,1),0)>10 THEN RAISE EXCEPTION 'You can submit up to 10 portfolio posts'; END IF;
  IF p_submit AND (NOT p_original_content_declared OR NOT p_watermark_free_declared) THEN
    RAISE EXCEPTION 'Confirm original, watermark-free content before submitting for assessment';
  END IF;
  v_status:=CASE WHEN p_submit THEN 'submitted' ELSE 'in_progress' END;
  UPDATE public.creator_onboarding_reviews SET
    status=v_status,original_content_declared=p_original_content_declared,
    watermark_free_declared=p_watermark_free_declared,
    ai_generated_content_declared=p_ai_generated_content_declared,
    ai_content_details=NULLIF(trim(COALESCE(p_ai_content_details,'')),''),
    portfolio_post_ids=COALESCE(p_portfolio_post_ids,'{}'::uuid[]),
    submitted_at=CASE WHEN p_submit THEN now() ELSE submitted_at END,
    updated_at=now()
  WHERE id=v_review.id;
  RETURN jsonb_build_object('success',true,'review_id',v_review.id,'status',v_status,'ends_at',v_review.ends_at);
END;
$$;
REVOKE ALL ON FUNCTION public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[],boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[],boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.expire_creator_onboarding_reviews()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.creator_onboarding_reviews SET status='expired',updated_at=now()
  WHERE status IN ('not_started','in_progress') AND ends_at IS NOT NULL AND ends_at<=now();
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.expire_creator_onboarding_reviews() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_creator_onboarding_reviews() TO service_role;

CREATE OR REPLACE FUNCTION public.badge_admin_complete_onboarding(p_review_id uuid,p_decision text,p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_review public.creator_onboarding_reviews%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('completed','rejected') THEN RAISE EXCEPTION 'Invalid onboarding decision'; END IF;
  SELECT * INTO v_review FROM public.creator_onboarding_reviews WHERE id=p_review_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Onboarding review not found'; END IF;
  IF p_decision='completed' AND (v_review.status<>'submitted' OR v_review.ends_at IS NULL OR v_review.ends_at>now()) THEN
    RAISE EXCEPTION 'Creator Onboarding assessment can be completed only after the 30-day period and a submitted application';
  END IF;
  IF p_decision='completed' AND (
    NOT v_review.original_content_declared OR NOT v_review.watermark_free_declared OR
    (v_review.ai_generated_content_declared AND NULLIF(trim(COALESCE(v_review.ai_content_details,'')),'') IS NULL)
  ) THEN RAISE EXCEPTION 'Required originality, watermark and AI declarations are incomplete'; END IF;
  UPDATE public.creator_onboarding_reviews SET status=p_decision,reviewer_id=auth.uid(),
    reviewer_notes=p_notes,completed_at=CASE WHEN p_decision='completed' THEN now() ELSE NULL END,
    monetization_eligible_at=CASE WHEN p_decision='completed' THEN now() ELSE NULL END,updated_at=now()
  WHERE id=p_review_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_review.user_id,'creator_onboarding_'||p_decision,'creator_onboarding_review',p_review_id,jsonb_build_object('notes',p_notes));
  RETURN jsonb_build_object('success',true,'review_id',p_review_id,'status',p_decision,
    'monetization_eligible_at',CASE WHEN p_decision='completed' THEN now() ELSE NULL END);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_complete_onboarding(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_complete_onboarding(uuid,text,text) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_request_handle_change(p_requested_handle text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_uid uuid:=auth.uid();v_current text;v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_requested_handle !~ '^[A-Za-z0-9_]{3,20}$' THEN RAISE EXCEPTION 'Handle must be 3–20 letters, numbers or underscores'; END IF;
  IF NOT EXISTS(SELECT 1 FROM public.verification_badges WHERE user_id=v_uid AND entitlement_type='permanent') THEN
    RAISE EXCEPTION 'Supervised handle changes are available only to permanent badge holders';
  END IF;
  IF EXISTS(SELECT 1 FROM public.badge_handle_change_requests WHERE user_id=v_uid AND status='approved') THEN
    RAISE EXCEPTION 'Permanent verification includes one supervised handle-change opportunity, which has already been used';
  END IF;
  IF EXISTS(SELECT 1 FROM public.badge_subscriptions WHERE user_id=v_uid AND status='active' AND current_period_end>now()) THEN
    RAISE EXCEPTION 'Monthly subscribers cannot change their handle while the subscription is active';
  END IF;
  SELECT username INTO v_current FROM public.profiles WHERE user_id=v_uid FOR UPDATE;
  IF lower(COALESCE(v_current,''))=lower(p_requested_handle) THEN RAISE EXCEPTION 'That is already your current handle'; END IF;
  IF EXISTS(SELECT 1 FROM public.profiles WHERE lower(username)=lower(p_requested_handle) AND user_id<>v_uid) THEN
    RAISE EXCEPTION 'That handle is already in use';
  END IF;
  IF EXISTS(SELECT 1 FROM public.badge_handle_change_requests WHERE user_id=v_uid AND status='pending') THEN
    RAISE EXCEPTION 'You already have a pending handle-change request';
  END IF;
  INSERT INTO public.badge_handle_change_requests(user_id,current_handle,requested_handle,status)
  VALUES(v_uid,COALESCE(v_current,''),p_requested_handle,'pending') RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'request_id',v_id,'status','pending');
END;
$$;
REVOKE ALL ON FUNCTION public.badge_request_handle_change(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_request_handle_change(text) TO authenticated;

CREATE OR REPLACE FUNCTION public.get_creator_monetizable_view_count()
RETURNS TABLE(is_eligible boolean,organic_views_90d bigint,lifetime_followers bigint,subscribers_30d bigint,monetizable_views bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path=''
AS $function$
  WITH identity AS (SELECT auth.uid() AS user_id),
  organic AS (SELECT COALESCE((SELECT gc.organic_views FROM public.get_creator_view_counts() gc),0)::bigint AS views),
  followers AS (
    SELECT COUNT(*)::bigint AS total FROM public.follows f,identity i WHERE f.following_id=i.user_id
  ),
  subscribers AS (
    SELECT COUNT(*)::bigint AS total FROM public.subscriptions s,identity i
    WHERE s.subscribed_to_id=i.user_id AND s.created_at>=now()-interval '30 days'
  ),
  onboarding AS (
    SELECT (
      NOT EXISTS(
        SELECT 1 FROM public.badge_purchase_orders po
        WHERE po.user_id=i.user_id AND po.plan='permanent' AND po.status IN ('paid_pending_identity','active')
      )
      OR EXISTS(
        SELECT 1 FROM public.creator_onboarding_reviews r
        WHERE r.user_id=i.user_id AND r.status='completed' AND r.monetization_eligible_at IS NOT NULL
          AND r.monetization_eligible_at<=now()
      )
    ) AS passed
    FROM identity i
  ),
  eligibility AS (
    SELECT (o.views>=100000 AND f.total>=5000 AND s.total>=50 AND n.passed) AS eligible,
      o.views,f.total AS follower_total,s.total AS subscriber_total
    FROM organic o CROSS JOIN followers f CROSS JOIN subscribers s CROSS JOIN onboarding n
  ),
  paid AS (
    SELECT COUNT(*)::bigint AS total FROM (
      SELECT v.content_id,COALESCE(v.viewer_id::text,v.device_id,'anonymous') AS viewer_key,
        date_bin(interval '30 minutes',v.created_at,timestamptz '2000-01-01 00:00:00+00') AS repeat_window
      FROM public.video_view_events v,identity i
      WHERE v.owner_id=i.user_id AND v.watch_seconds>=30 AND v.is_boosted IS FALSE
        AND (v.viewer_id IS NOT NULL OR v.device_id IS NOT NULL)
      GROUP BY v.content_id,COALESCE(v.viewer_id::text,v.device_id,'anonymous'),
        date_bin(interval '30 minutes',v.created_at,timestamptz '2000-01-01 00:00:00+00')
    ) distinct_paid_windows
  )
  SELECT e.eligible,e.views,e.follower_total,e.subscriber_total,
    CASE WHEN e.eligible THEN p.total ELSE NULL END
  FROM eligibility e CROSS JOIN paid p;
$function$;
REVOKE ALL ON FUNCTION public.get_creator_monetizable_view_count() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.get_creator_monetizable_view_count() TO authenticated;

COMMIT;