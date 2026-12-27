BEGIN;
ALTER TABLE public.creator_onboarding_reviews DROP CONSTRAINT IF EXISTS creator_onboarding_reviews_status_check;
ALTER TABLE public.creator_onboarding_reviews ADD CONSTRAINT creator_onboarding_reviews_status_check
CHECK(status=ANY(ARRAY['not_started','in_progress','submitted','under_review','completed','rejected','expired']::text[]));

CREATE OR REPLACE FUNCTION public.expire_creator_onboarding_reviews()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.creator_onboarding_reviews SET status='expired',updated_at=now()
  WHERE status IN ('not_started','in_progress','submitted','under_review')
    AND ends_at IS NOT NULL AND ends_at<=now();
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.expire_creator_onboarding_reviews() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_creator_onboarding_reviews() TO service_role;

DO $$
DECLARE v_job_id bigint;
BEGIN
  SELECT jobid INTO v_job_id FROM cron.job WHERE jobname='banterlore-expire-creator-onboarding' LIMIT 1;
  IF v_job_id IS NOT NULL THEN PERFORM cron.unschedule(v_job_id); END IF;
  PERFORM cron.schedule('banterlore-expire-creator-onboarding','*/15 * * * *','select public.expire_creator_onboarding_reviews();');
END
$$;

CREATE OR REPLACE FUNCTION public.badge_admin_complete_onboarding(p_review_id uuid,p_decision text,p_notes text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_review public.creator_onboarding_reviews%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('completed','rejected','in_progress') THEN RAISE EXCEPTION 'Invalid onboarding decision'; END IF;
  SELECT * INTO v_review FROM public.creator_onboarding_reviews WHERE id=p_review_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Onboarding review not found'; END IF;
  IF p_decision='completed' AND v_review.ends_at IS NOT NULL AND v_review.ends_at<=now() THEN
    RAISE EXCEPTION 'The 30-day Creator Onboarding period has expired';
  END IF;
  IF p_decision='completed' AND (
    NOT v_review.original_content_declared OR NOT v_review.watermark_free_declared OR
    (v_review.ai_generated_content_declared AND NULLIF(trim(COALESCE(v_review.ai_content_details,'')),'') IS NULL)
  ) THEN RAISE EXCEPTION 'Required originality, watermark and AI declarations are incomplete'; END IF;
  UPDATE public.creator_onboarding_reviews SET status=p_decision,reviewer_id=auth.uid(),
    reviewer_notes=p_notes,completed_at=CASE WHEN p_decision='completed' THEN now() ELSE NULL END,updated_at=now()
  WHERE id=p_review_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_review.user_id,'creator_onboarding_'||p_decision,'creator_onboarding_review',p_review_id,jsonb_build_object('notes',p_notes));
  RETURN jsonb_build_object('success',true,'review_id',p_review_id,'status',p_decision);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_complete_onboarding(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_complete_onboarding(uuid,text,text) TO authenticated;
COMMIT;