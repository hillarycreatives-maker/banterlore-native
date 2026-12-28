BEGIN;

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
DECLARE
  v_attr public.invite_win_attributions%ROWTYPE;
  v_campaign public.invite_win_campaigns%ROWTYPE;
  v_created timestamptz;
BEGIN
  IF auth.role() <> 'service_role' THEN
    RAISE EXCEPTION 'Service role required' USING ERRCODE='42501';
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
  SELECT * INTO v_campaign FROM public.invite_win_campaigns
  WHERE id=v_attr.campaign_id FOR UPDATE;
  IF NOT FOUND THEN RETURN jsonb_build_object('success',false,'status','campaign_not_found'); END IF;
  IF v_campaign.finalized_at IS NOT NULL THEN
    RETURN jsonb_build_object('success',false,'status','campaign_finalized');
  END IF;
  IF p_integrity_verdict NOT IN ('MEETS_DEVICE_INTEGRITY','MEETS_STRONG_INTEGRITY')
     OR p_app_recognition_verdict <> 'PLAY_RECOGNIZED'
     OR p_licensing_verdict <> 'LICENSED' THEN
    RETURN jsonb_build_object('success',false,'status','integrity_rejected');
  END IF;
  SELECT created_at INTO v_created FROM auth.users WHERE id=p_user_id;
  IF v_created IS NULL OR v_created < v_campaign.starts_at OR v_created >= v_campaign.ends_at THEN
    UPDATE public.invite_win_attributions
    SET status='rejected',rejection_reason='Account was not newly created during the campaign',updated_at=now()
    WHERE id=v_attr.id;
    RETURN jsonb_build_object('success',false,'status','account_not_new_during_campaign');
  END IF;
  IF EXISTS (
    SELECT 1 FROM public.profiles
    WHERE device_hash=p_device_hash AND user_id NOT IN (p_user_id,v_attr.inviter_user_id)
  ) THEN
    UPDATE public.invite_win_attributions
    SET status='rejected',rejection_reason='Device is linked to another account',updated_at=now()
    WHERE id=v_attr.id;
    RETURN jsonb_build_object('success',false,'status','device_account_conflict');
  END IF;
  IF EXISTS (
    SELECT 1 FROM public.invite_win_attributions
    WHERE campaign_id=v_attr.campaign_id AND invitee_user_id=p_user_id
  ) THEN
    UPDATE public.invite_win_attributions
    SET status='rejected',rejection_reason='Account already attributed',updated_at=now()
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

CREATE OR REPLACE FUNCTION public.invite_win_pause_campaign(p_campaign_id uuid,p_pause boolean DEFAULT true)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE v_status text;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501';
  END IF;
  UPDATE public.invite_win_campaigns
  SET status=CASE WHEN p_pause THEN 'paused' ELSE 'published' END,updated_at=now()
  WHERE id=p_campaign_id
    AND status IN ('published','paused')
    AND (p_pause OR ends_at>now())
    AND finalized_at IS NULL
  RETURNING status INTO v_status;
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found, finalized, or outside its active period'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),CASE WHEN p_pause THEN 'invite_win_paused' ELSE 'invite_win_resumed' END,
    'invite_win_campaign',p_campaign_id,'{}'::jsonb);
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'status',v_status);
END;
$$;

REVOKE ALL ON FUNCTION public.invite_win_complete_registration(uuid,text,text,text,text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_complete_registration(uuid,text,text,text,text) TO service_role;
REVOKE ALL ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.invite_win_pause_campaign(uuid,boolean) TO authenticated;

COMMIT;