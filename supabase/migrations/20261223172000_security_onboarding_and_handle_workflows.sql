BEGIN;

-- Remove public/anonymous entry points from the new privileged workflows.
REVOKE ALL ON FUNCTION public.badge_admin_review_identity(uuid,text,text) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.badge_admin_set_monthly_price(numeric,boolean) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.badge_create_purchase_order(text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_identity(uuid,text,text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.badge_admin_set_monthly_price(numeric,boolean) TO authenticated;
GRANT EXECUTE ON FUNCTION public.badge_create_purchase_order(text,text) TO authenticated;
DROP FUNCTION IF EXISTS public.badge_create_purchase_order(text);

REVOKE ALL ON FUNCTION public.invite_win_get_dashboard() FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_create_campaign(text,timestamptz) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_publish_campaign(uuid) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_finalize_campaign(uuid) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_admin_get_overview() FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_admin_review_attribution(uuid,text,text) FROM PUBLIC,anon;
REVOKE ALL ON FUNCTION public.invite_win_admin_set_payout(uuid,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.invite_win_get_dashboard() TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_create_campaign(text,timestamptz) TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_publish_campaign(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_finalize_campaign(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_get_overview() TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_review_attribution(uuid,text,text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_set_payout(uuid,text,text) TO authenticated;

-- Retire the old invitation RPC surface; legacy records remain archived but cannot be used.
REVOKE ALL ON FUNCTION public.record_invite(uuid,uuid,text,text) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.get_invite_status(uuid) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.record_device_invite_install(text,text) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.check_invite_device_eligibility(uuid,text) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.apply_verified_identity(uuid,text,text,text,jsonb,numeric,text) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.admin_set_verification_badge(uuid,boolean,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_set_verification_badge(uuid,boolean,text) TO authenticated;

-- Identity submissions must pass through the private R2 upload verifier, never a client RPC.
DROP FUNCTION IF EXISTS public.badge_submit_identity_application(text,date,text,text,text,text);
CREATE OR REPLACE FUNCTION public.badge_submit_identity_application_service(
  p_user_id uuid,p_legal_name text,p_date_of_birth date,p_handle text,
  p_document_type text,p_document_key text,p_document_sha256 text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_profile public.profiles%ROWTYPE;v_payment_name text;v_match boolean:=false;v_id uuid;
BEGIN
  IF auth.role()<>'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  IF p_user_id IS NULL OR NULLIF(trim(COALESCE(p_legal_name,'')),'') IS NULL OR NULLIF(trim(COALESCE(p_handle,'')),'') IS NULL THEN
    RAISE EXCEPTION 'User, legal name and handle are required';
  END IF;
  IF p_date_of_birth IS NULL OR p_date_of_birth>(current_date-interval '18 years')::date THEN
    RAISE EXCEPTION 'Verification badge identity review is restricted to people aged 18 or older';
  END IF;
  IF p_document_type NOT IN ('national_id','passport','drivers_license') THEN RAISE EXCEPTION 'Invalid identity document type'; END IF;
  IF p_document_key NOT LIKE ('identity-documents/'||p_user_id::text||'/%') OR p_document_key LIKE '%..%' THEN
    RAISE EXCEPTION 'Identity document key is not owned by this account';
  END IF;
  IF p_document_sha256 !~ '^[a-fA-F0-9]{64}$' THEN RAISE EXCEPTION 'Invalid document digest'; END IF;
  SELECT * INTO v_profile FROM public.profiles WHERE user_id=p_user_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Profile not found'; END IF;
  IF v_profile.username IS DISTINCT FROM p_handle THEN RAISE EXCEPTION 'Handle changed while identity application was prepared'; END IF;
  IF v_profile.date_of_birth IS DISTINCT FROM p_date_of_birth THEN RAISE EXCEPTION 'Date of birth must match the BanterLore profile'; END IF;
  SELECT payment_legal_name INTO v_payment_name FROM public.badge_purchase_orders
  WHERE user_id=p_user_id AND status IN ('paid_pending_identity','active') ORDER BY paid_at DESC LIMIT 1;
  IF v_payment_name IS NOT NULL THEN
    v_match:=lower(regexp_replace(trim(v_payment_name),'[[:space:]]+','','g'))=
             lower(regexp_replace(trim(p_legal_name),'[[:space:]]+','','g'));
  END IF;
  INSERT INTO public.badge_identity_applications(
    user_id,legal_name,date_of_birth,handle_at_submission,payment_name,payment_name_match,
    id_document_type,id_document_key,id_document_sha256,status
  ) VALUES(p_user_id,trim(p_legal_name),p_date_of_birth,p_handle,v_payment_name,v_match,
    p_document_type,p_document_key,lower(p_document_sha256),'pending')
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'application_id',v_id,'status','pending','payment_name_match',v_match);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_submit_identity_application_service(uuid,text,date,text,text,text,text) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.badge_submit_identity_application_service(uuid,text,date,text,text,text,text) TO service_role;

-- Creator Onboarding user progress is restricted to an RPC that exposes only declaration fields.
DROP POLICY IF EXISTS creator_onboarding_reviews_owner_update ON public.creator_onboarding_reviews;
REVOKE UPDATE ON public.creator_onboarding_reviews FROM anon,authenticated;
CREATE OR REPLACE FUNCTION public.creator_onboarding_update_progress(
  p_original_content_declared boolean,
  p_watermark_free_declared boolean,
  p_ai_generated_content_declared boolean,
  p_ai_content_details text DEFAULT NULL,
  p_portfolio_post_ids uuid[] DEFAULT '{}'::uuid[]
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_review public.creator_onboarding_reviews%ROWTYPE;
BEGIN
  IF auth.uid() IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_review FROM public.creator_onboarding_reviews
  WHERE user_id=auth.uid() AND status IN ('not_started','in_progress')
  ORDER BY created_at DESC LIMIT 1 FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'No active permanent-badge Creator Onboarding review was found'; END IF;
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
  UPDATE public.creator_onboarding_reviews SET
    status='in_progress',original_content_declared=p_original_content_declared,
    watermark_free_declared=p_watermark_free_declared,
    ai_generated_content_declared=p_ai_generated_content_declared,
    ai_content_details=NULLIF(trim(COALESCE(p_ai_content_details,'')),''),
    portfolio_post_ids=COALESCE(p_portfolio_post_ids,'{}'::uuid[]),updated_at=now()
  WHERE id=v_review.id;
  RETURN jsonb_build_object('success',true,'review_id',v_review.id,'status','in_progress','ends_at',v_review.ends_at);
END;
$$;
REVOKE ALL ON FUNCTION public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[]) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_onboarding_update_progress(boolean,boolean,boolean,text,uuid[]) TO authenticated;

CREATE OR REPLACE FUNCTION public.badge_admin_complete_onboarding(
  p_review_id uuid,p_decision text,p_notes text DEFAULT NULL
)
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

CREATE OR REPLACE FUNCTION public.invite_win_admin_restore_attribution(p_attribution_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  UPDATE public.invite_win_attributions SET status='registered',rejection_reason=NULL,updated_at=now()
  WHERE id=p_attribution_id AND status='under_review' AND invitee_user_id IS NOT NULL AND credited_at IS NOT NULL;
  IF NOT FOUND THEN RAISE EXCEPTION 'Under-review registered attribution not found'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_attribution_restored','invite_win_attribution',p_attribution_id,'{}'::jsonb);
  RETURN jsonb_build_object('success',true,'status','registered');
END;
$$;
REVOKE ALL ON FUNCTION public.invite_win_admin_restore_attribution(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_restore_attribution(uuid) TO authenticated;

CREATE OR REPLACE FUNCTION public.invite_win_finalize_campaign(p_campaign_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_campaign public.invite_win_campaigns%ROWTYPE;v_count integer;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns WHERE id=p_campaign_id FOR UPDATE;
  IF NOT FOUND OR v_campaign.status<>'completed' OR v_campaign.ends_at IS NULL OR now()<v_campaign.ends_at THEN
    RAISE EXCEPTION 'Only a completed 60-day campaign can be finalized';
  END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_attributions WHERE campaign_id=p_campaign_id AND status='under_review') THEN
    RAISE EXCEPTION 'Resolve all under-review referrals before finalizing winners';
  END IF;
  WITH counts AS (
    SELECT inviter_user_id user_id,count(*)::integer referrals FROM public.invite_win_attributions
    WHERE campaign_id=p_campaign_id AND status='registered' AND credited_at IS NOT NULL
    GROUP BY inviter_user_id HAVING count(*)>=5
  ), ranked AS (
    SELECT user_id,referrals,rank() OVER(ORDER BY referrals DESC) competition_rank,
      count(*) OVER(PARTITION BY referrals) tied_users FROM counts
  ), slots AS (
    SELECT (x->>'rank')::integer rank,(x->>'amount_kes')::numeric amount
    FROM jsonb_array_elements(v_campaign.prizes) x
  ), allocated AS (
    SELECT r.user_id,r.referrals,r.competition_rank,r.tied_users,
      COALESCE(sum(s.amount),0)/r.tied_users prize_amount
    FROM ranked r LEFT JOIN slots s ON s.rank>=r.competition_rank AND s.rank<r.competition_rank+r.tied_users
    WHERE r.competition_rank<=5 GROUP BY r.user_id,r.referrals,r.competition_rank,r.tied_users
  )
  INSERT INTO public.invite_win_winners(campaign_id,user_id,competition_rank,referrals_count,tied_users,prize_amount_kes,payout_status)
  SELECT p_campaign_id,user_id,competition_rank,referrals,tied_users,round(prize_amount,2),'pending' FROM allocated
  ON CONFLICT(campaign_id,user_id) DO UPDATE SET competition_rank=EXCLUDED.competition_rank,
    referrals_count=EXCLUDED.referrals_count,tied_users=EXCLUDED.tied_users,prize_amount_kes=EXCLUDED.prize_amount_kes;
  GET DIAGNOSTICS v_count=ROW_COUNT;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_win_finalized','invite_win_campaign',p_campaign_id,jsonb_build_object('winner_records',v_count));
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'winner_records',v_count);
END;
$$;
REVOKE ALL ON FUNCTION public.invite_win_finalize_campaign(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.invite_win_finalize_campaign(uuid) TO authenticated;

-- Enforce the published prize distribution and duration.
ALTER TABLE public.invite_win_campaigns DROP CONSTRAINT IF EXISTS invite_win_fixed_prizes;
ALTER TABLE public.invite_win_campaigns ADD CONSTRAINT invite_win_fixed_prizes CHECK (
  prizes='[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb
);
ALTER TABLE public.invite_win_campaigns DROP CONSTRAINT IF EXISTS invite_win_fixed_duration;
ALTER TABLE public.invite_win_campaigns ADD CONSTRAINT invite_win_fixed_duration CHECK(duration_days=60 AND referral_target=5 AND prize_pool_kes=50000);

-- Expired, unpaid checkout reservations are released so the 500 permanent slots remain usable.
CREATE OR REPLACE FUNCTION public.expire_stale_badge_purchase_orders()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.badge_purchase_orders SET status='expired',updated_at=now()
  WHERE status IN ('pending','initialized') AND reserved_until<=now();
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.expire_stale_badge_purchase_orders() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_stale_badge_purchase_orders() TO service_role;
DO $$
DECLARE v_job_id bigint;
BEGIN
  SELECT jobid INTO v_job_id FROM cron.job WHERE jobname='banterlore-expire-stale-badge-orders' LIMIT 1;
  IF v_job_id IS NOT NULL THEN PERFORM cron.unschedule(v_job_id); END IF;
  PERFORM cron.schedule('banterlore-expire-stale-badge-orders','*/5 * * * *','select public.expire_stale_badge_purchase_orders();');
END
$$;

-- The paid badge is granted by the system, not by the purchaser.
CREATE OR REPLACE FUNCTION public.set_paid_badge_grantor()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=public,pg_temp AS $$
BEGIN
  IF NEW.purchase_order_id IS NOT NULL AND NEW.notes='Paid verification; identity approved' THEN NEW.granted_by:=NULL; END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_set_paid_badge_grantor ON public.verification_badges;
CREATE TRIGGER trg_set_paid_badge_grantor BEFORE INSERT OR UPDATE ON public.verification_badges
FOR EACH ROW EXECUTE FUNCTION public.set_paid_badge_grantor();

COMMIT;