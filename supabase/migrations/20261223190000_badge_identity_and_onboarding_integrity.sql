BEGIN;

CREATE OR REPLACE FUNCTION public.badge_update_own_date_of_birth(p_date_of_birth date)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_uid uuid:=auth.uid();
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_date_of_birth IS NULL OR p_date_of_birth>(current_date-interval '18 years')::date THEN
    RAISE EXCEPTION 'Verification is available only to people aged 18 or older';
  END IF;
  IF EXISTS(
    SELECT 1 FROM public.badge_identity_applications
    WHERE user_id=v_uid AND status IN ('pending','under_review','approved')
  ) AND EXISTS(
    SELECT 1 FROM public.profiles WHERE user_id=v_uid AND date_of_birth IS DISTINCT FROM p_date_of_birth
  ) THEN
    RAISE EXCEPTION 'Date of birth is locked after identity verification has been submitted';
  END IF;
  PERFORM set_config('app.bypass_profile_guard','on',true);
  UPDATE public.profiles SET date_of_birth=p_date_of_birth WHERE user_id=v_uid;
  IF NOT FOUND THEN RAISE EXCEPTION 'Profile not found'; END IF;
  RETURN jsonb_build_object('success',true,'date_of_birth',p_date_of_birth);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_update_own_date_of_birth(date) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_update_own_date_of_birth(date) TO authenticated;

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
  IF p_submit AND (NOT p_original_content_declared OR NOT p_watermark_free_declared OR p_ai_generated_content_declared) THEN
    RAISE EXCEPTION 'Assessment requires original, watermark-free content without AI-generated content';
  END IF;
  v_status:=CASE WHEN p_submit THEN 'submitted' ELSE 'in_progress' END;
  UPDATE public.creator_onboarding_reviews SET
    status=v_status,original_content_declared=p_original_content_declared,
    watermark_free_declared=p_watermark_free_declared,
    ai_generated_content_declared=p_ai_generated_content_declared,
    ai_content_details=NULLIF(trim(COALESCE(p_ai_content_details,'')),''),
    portfolio_post_ids=COALESCE(p_portfolio_post_ids,'{}'::uuid[]),
    submitted_at=CASE WHEN p_submit THEN now() ELSE submitted_at END,updated_at=now()
  WHERE id=v_review.id;
  RETURN jsonb_build_object('success',true,'review_id',v_review.id,'status',v_status,'ends_at',v_review.ends_at);
END;
$$;
REVOKE ALL ON FUNCTION public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[],boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[],boolean) TO authenticated;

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
    NOT v_review.original_content_declared OR NOT v_review.watermark_free_declared OR v_review.ai_generated_content_declared
  ) THEN RAISE EXCEPTION 'Assessment requires original, watermark-free content without AI-generated content'; END IF;
  UPDATE public.creator_onboarding_reviews SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,
    completed_at=CASE WHEN p_decision='completed' THEN now() ELSE NULL END,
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

CREATE OR REPLACE FUNCTION public.badge_admin_review_handle_change(p_request_id uuid,p_decision text,p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_req public.badge_handle_change_requests%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('approved','rejected') THEN RAISE EXCEPTION 'Invalid handle-change decision'; END IF;
  SELECT * INTO v_req FROM public.badge_handle_change_requests WHERE id=p_request_id FOR UPDATE;
  IF NOT FOUND OR v_req.status<>'pending' THEN RAISE EXCEPTION 'Pending handle-change request not found'; END IF;
  IF p_decision='approved' THEN
    IF EXISTS(SELECT 1 FROM public.profiles WHERE lower(username)=lower(v_req.requested_handle) AND user_id<>v_req.user_id) THEN
      RAISE EXCEPTION 'Requested handle is no longer available';
    END IF;
    PERFORM set_config('app.bypass_profile_guard','on',true);
    PERFORM set_config('app.approved_badge_handle_change','on',true);
    UPDATE public.profiles SET username=v_req.requested_handle WHERE user_id=v_req.user_id;
  END IF;
  UPDATE public.badge_handle_change_requests SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,reviewed_at=now()
  WHERE id=p_request_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_req.user_id,'handle_change_'||p_decision,'badge_handle_change_request',p_request_id,jsonb_build_object('requested_handle',v_req.requested_handle,'notes',p_notes));
  RETURN jsonb_build_object('success',true,'request_id',p_request_id,'status',p_decision);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_review_handle_change(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_handle_change(uuid,text,text) TO authenticated;

CREATE OR REPLACE FUNCTION public.expire_monthly_badge_entitlements()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.badge_subscriptions SET status='expired',updated_at=now()
  WHERE status IN ('active','past_due','cancelled') AND current_period_end IS NOT NULL AND current_period_end<=now();
  WITH expired AS (
    DELETE FROM public.verification_badges
    WHERE entitlement_type='monthly' AND expires_at IS NOT NULL AND expires_at<=now()
    RETURNING user_id
  )
  UPDATE public.profiles p SET is_verified=false,verified_legal_name=NULL,verified_at=NULL
  WHERE p.user_id IN (SELECT user_id FROM expired);
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.expire_monthly_badge_entitlements() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_monthly_badge_entitlements() TO service_role;

COMMIT;