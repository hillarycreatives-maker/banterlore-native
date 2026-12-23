BEGIN;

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
  IF auth.role() <> 'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  IF p_inviter_user_id IS NULL OR p_device_hash IS NULL OR length(p_device_hash) <> 64 THEN
    RETURN jsonb_build_object('success',false,'status','invalid_attribution');
  END IF;
  IF p_integrity_verdict NOT IN ('MEETS_DEVICE_INTEGRITY','MEETS_STRONG_INTEGRITY')
     OR p_app_recognition_verdict <> 'PLAY_RECOGNIZED' OR p_licensing_verdict <> 'LICENSED' THEN
    RETURN jsonb_build_object('success',false,'status','integrity_rejected');
  END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns
  WHERE status='published' AND now() >= starts_at AND now() < ends_at
  ORDER BY starts_at DESC LIMIT 1;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'status','no_active_campaign'); END IF;
  IF p_install_begin_at IS NULL OR p_referrer_click_at IS NULL
     OR p_install_begin_at < v_campaign.starts_at OR p_install_begin_at >= v_campaign.ends_at
     OR p_referrer_click_at < v_campaign.starts_at OR p_referrer_click_at > p_install_begin_at
     OR p_install_begin_at > now() + interval '5 minutes' THEN
    RETURN jsonb_build_object('success',false,'status','install_outside_campaign_window');
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE user_id=p_inviter_user_id) THEN
    RETURN jsonb_build_object('success',false,'status','invalid_inviter');
  END IF;
  IF EXISTS (SELECT 1 FROM public.profiles WHERE user_id=p_inviter_user_id AND device_hash=p_device_hash) THEN
    RETURN jsonb_build_object('success',false,'status','self_referral');
  END IF;
  IF EXISTS (SELECT 1 FROM public.profiles WHERE device_hash=p_device_hash AND user_id<>p_inviter_user_id) THEN
    RETURN jsonb_build_object('success',false,'status','device_already_linked_to_account');
  END IF;
  INSERT INTO public.invite_win_attributions(
    campaign_id,inviter_user_id,device_hash,install_begin_at,referrer_click_at,
    integrity_verdict,app_recognition_verdict,licensing_verdict,source,ip_hash,status
  ) VALUES (
    v_campaign.id,p_inviter_user_id,p_device_hash,p_install_begin_at,p_referrer_click_at,
    p_integrity_verdict,p_app_recognition_verdict,p_licensing_verdict,
    COALESCE(NULLIF(p_source,''),'play_install_referrer'),p_ip_hash,'installed'
  ) ON CONFLICT (device_hash) DO NOTHING RETURNING id INTO v_id;
  IF v_id IS NULL THEN RETURN jsonb_build_object('success',false,'status','device_already_attributed'); END IF;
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
  IF auth.role() <> 'service_role' THEN RAISE EXCEPTION 'Service role required' USING ERRCODE='42501'; END IF;
  IF p_user_id IS NULL OR p_device_hash IS NULL OR length(p_device_hash) <> 64 THEN
    RETURN jsonb_build_object('success',false,'status','invalid_registration');
  END IF;
  SELECT * INTO v_attr FROM public.invite_win_attributions WHERE device_hash=p_device_hash FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'status','no_matching_install'); END IF;
  IF v_attr.status='registered' THEN
    IF v_attr.invitee_user_id=p_user_id THEN RETURN jsonb_build_object('success',true,'status','already_credited','credited',true); END IF;
    RETURN jsonb_build_object('success',false,'status','device_already_used');
  END IF;
  IF v_attr.status <> 'installed' OR v_attr.inviter_user_id=p_user_id THEN
    RETURN jsonb_build_object('success',false,'status','ineligible_attribution');
  END IF;
  IF p_integrity_verdict NOT IN ('MEETS_DEVICE_INTEGRITY','MEETS_STRONG_INTEGRITY')
     OR p_app_recognition_verdict <> 'PLAY_RECOGNIZED' OR p_licensing_verdict <> 'LICENSED' THEN
    RETURN jsonb_build_object('success',false,'status','integrity_rejected');
  END IF;
  SELECT created_at INTO v_created FROM auth.users WHERE id=p_user_id;
  IF v_created IS NULL OR v_created < (SELECT starts_at FROM public.invite_win_campaigns WHERE id=v_attr.campaign_id)
     OR v_created >= (SELECT ends_at FROM public.invite_win_campaigns WHERE id=v_attr.campaign_id) THEN
    UPDATE public.invite_win_attributions SET status='rejected',rejection_reason='Account was not newly created during the campaign',updated_at=now()
    WHERE id=v_attr.id;
    RETURN jsonb_build_object('success',false,'status','account_not_new_during_campaign');
  END IF;
  IF EXISTS (SELECT 1 FROM public.profiles WHERE device_hash=p_device_hash AND user_id NOT IN (p_user_id,v_attr.inviter_user_id)) THEN
    UPDATE public.invite_win_attributions SET status='rejected',rejection_reason='Device is linked to another account',updated_at=now()
    WHERE id=v_attr.id;
    RETURN jsonb_build_object('success',false,'status','device_account_conflict');
  END IF;
  IF EXISTS (SELECT 1 FROM public.invite_win_attributions WHERE campaign_id=v_attr.campaign_id AND invitee_user_id=p_user_id) THEN
    UPDATE public.invite_win_attributions SET status='rejected',rejection_reason='Account already attributed',updated_at=now()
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

CREATE OR REPLACE FUNCTION public.invite_win_publish_campaign(p_campaign_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_start timestamptz := now();
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_campaigns WHERE status='published') THEN
    RAISE EXCEPTION 'Another Invite & Win campaign is already published';
  END IF;
  UPDATE public.invite_win_campaigns SET status='published',starts_at=v_start,ends_at=v_start+interval '60 days',
    published_by=auth.uid(),updated_at=now()
  WHERE id=p_campaign_id AND status IN ('draft','paused');
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found or cannot be published'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_win_published','invite_win_campaign',p_campaign_id,jsonb_build_object('starts_at',v_start,'ends_at',v_start+interval '60 days'));
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'starts_at',v_start,'ends_at',v_start+interval '60 days');
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_pause_campaign(p_campaign_id uuid,p_pause boolean DEFAULT true)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_status text;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  UPDATE public.invite_win_campaigns SET status=CASE WHEN p_pause THEN 'paused' ELSE 'published' END,updated_at=now()
  WHERE id=p_campaign_id AND status IN ('published','paused') RETURNING status INTO v_status;
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found or cannot change status'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),CASE WHEN p_pause THEN 'invite_win_paused' ELSE 'invite_win_resumed' END,'invite_win_campaign',p_campaign_id,'{}'::jsonb);
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'status',v_status);
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_finalize_campaign(p_campaign_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_campaign public.invite_win_campaigns%ROWTYPE; v_count integer;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns WHERE id=p_campaign_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found'; END IF;
  IF now()<v_campaign.ends_at THEN RAISE EXCEPTION 'Campaign cannot be finalized before its 60-day period ends'; END IF;
  WITH counts AS (
    SELECT inviter_user_id user_id,count(*)::integer referrals
    FROM public.invite_win_attributions
    WHERE campaign_id=p_campaign_id AND status='registered' AND credited_at IS NOT NULL
    GROUP BY inviter_user_id HAVING count(*)>=5
  ), ranked AS (
    SELECT user_id,referrals,rank() OVER(ORDER BY referrals DESC) competition_rank,
           count(*) OVER(PARTITION BY referrals) tied_users
    FROM counts
  ), prize_slots AS (
    SELECT (x->>'rank')::integer rank,(x->>'amount_kes')::numeric amount
    FROM jsonb_array_elements(v_campaign.prizes) x
  ), allocated AS (
    SELECT r.user_id,r.referrals,r.competition_rank,r.tied_users,
           COALESCE(sum(ps.amount),0) / r.tied_users AS prize_amount
    FROM ranked r LEFT JOIN prize_slots ps
      ON ps.rank>=r.competition_rank AND ps.rank<r.competition_rank+r.tied_users
    WHERE r.competition_rank<=5
    GROUP BY r.user_id,r.referrals,r.competition_rank,r.tied_users
  )
  INSERT INTO public.invite_win_winners(campaign_id,user_id,competition_rank,referrals_count,tied_users,prize_amount_kes,payout_status)
  SELECT p_campaign_id,user_id,competition_rank,referrals,tied_users,round(prize_amount,2),'pending'
  FROM allocated
  ON CONFLICT(campaign_id,user_id) DO UPDATE SET competition_rank=EXCLUDED.competition_rank,
    referrals_count=EXCLUDED.referrals_count,tied_users=EXCLUDED.tied_users,prize_amount_kes=EXCLUDED.prize_amount_kes;
  GET DIAGNOSTICS v_count=ROW_COUNT;
  UPDATE public.invite_win_campaigns SET status='completed',updated_at=now() WHERE id=p_campaign_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_win_finalized','invite_win_campaign',p_campaign_id,jsonb_build_object('winner_records',v_count));
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'winner_records',v_count);
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_admin_get_overview()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_campaign public.invite_win_campaigns%ROWTYPE; v_attributions jsonb; v_winners jsonb;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns ORDER BY created_at DESC LIMIT 1;
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'id',a.id,'inviter_user_id',a.inviter_user_id,'inviter_handle',ip.username,
    'invitee_user_id',a.invitee_user_id,'invitee_handle',ep.username,'status',a.status,
    'risk_score',a.risk_score,'risk_flags',a.risk_flags,'rejection_reason',a.rejection_reason,
    'installed_at',a.installed_at,'registered_at',a.registered_at
  ) ORDER BY a.created_at DESC),'[]'::jsonb)
  INTO v_attributions FROM public.invite_win_attributions a
  LEFT JOIN public.profiles ip ON ip.user_id=a.inviter_user_id
  LEFT JOIN public.profiles ep ON ep.user_id=a.invitee_user_id
  WHERE v_campaign.id IS NOT NULL AND a.campaign_id=v_campaign.id;
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'id',w.id,'user_id',w.user_id,'username',p.username,'rank',w.competition_rank,
    'referrals',w.referrals_count,'tied_users',w.tied_users,'prize_kes',w.prize_amount_kes,
    'payout_status',w.payout_status,'payout_reference',w.payout_reference
  ) ORDER BY w.competition_rank,w.user_id),'[]'::jsonb)
  INTO v_winners FROM public.invite_win_winners w
  LEFT JOIN public.profiles p ON p.user_id=w.user_id
  WHERE v_campaign.id IS NOT NULL AND w.campaign_id=v_campaign.id;
  RETURN jsonb_build_object('campaign',CASE WHEN v_campaign.id IS NULL THEN NULL ELSE to_jsonb(v_campaign) END,
    'attributions',v_attributions,'winners',v_winners);
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_admin_review_attribution(
  p_attribution_id uuid,p_decision text,p_reason text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('under_review','rejected') THEN RAISE EXCEPTION 'Invalid attribution decision'; END IF;
  UPDATE public.invite_win_attributions SET status=p_decision,rejection_reason=p_reason,updated_at=now()
  WHERE id=p_attribution_id AND status IN ('installed','registered','under_review');
  IF NOT FOUND THEN RAISE EXCEPTION 'Attribution not found or already finalized'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_attribution_'||p_decision,'invite_win_attribution',p_attribution_id,jsonb_build_object('reason',p_reason));
  RETURN jsonb_build_object('success',true,'status',p_decision);
END;
$$;

CREATE OR REPLACE FUNCTION public.invite_win_admin_set_payout(
  p_winner_id uuid,p_status text,p_reference text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_status NOT IN ('approved','paid','held','cancelled') THEN RAISE EXCEPTION 'Invalid payout status'; END IF;
  UPDATE public.invite_win_winners SET payout_status=p_status,payout_reference=p_reference,
    approved_by=CASE WHEN p_status IN ('approved','paid') THEN auth.uid() ELSE approved_by END,
    paid_at=CASE WHEN p_status='paid' THEN now() ELSE paid_at END
  WHERE id=p_winner_id;
  IF NOT FOUND THEN RAISE EXCEPTION 'Winner record not found'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_payout_'||p_status,'invite_win_winner',p_winner_id,jsonb_build_object('reference',p_reference));
  RETURN jsonb_build_object('success',true,'status',p_status);
END;
$$;

CREATE OR REPLACE FUNCTION public.expire_invite_win_campaigns()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.invite_win_campaigns SET status='completed',updated_at=now()
  WHERE status='published' AND ends_at<=now();
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;

REVOKE ALL ON FUNCTION public.invite_win_publish_campaign(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_publish_campaign(uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_finalize_campaign(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_finalize_campaign(uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_admin_get_overview() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_get_overview() TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_admin_review_attribution(uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_review_attribution(uuid,text,text) TO authenticated;
REVOKE ALL ON FUNCTION public.invite_win_admin_set_payout(uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.invite_win_admin_set_payout(uuid,text,text) TO authenticated;
REVOKE ALL ON FUNCTION public.expire_invite_win_campaigns() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_invite_win_campaigns() TO service_role;

DO $$
DECLARE v_job_id bigint;
BEGIN
  SELECT jobid INTO v_job_id FROM cron.job WHERE jobname='banterlore-expire-invite-win-campaigns' LIMIT 1;
  IF v_job_id IS NOT NULL THEN PERFORM cron.unschedule(v_job_id); END IF;
  PERFORM cron.schedule('banterlore-expire-invite-win-campaigns','*/5 * * * *','select public.expire_invite_win_campaigns();');
END
$$;

COMMIT;