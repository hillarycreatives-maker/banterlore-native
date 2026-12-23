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
DECLARE
  v_campaign public.invite_win_campaigns%ROWTYPE;
  v_id uuid;
  v_ip_count integer := 0;
  v_risk_score integer := 0;
  v_risk_flags text[] := '{}';
BEGIN
  IF auth.role() <> 'service_role' THEN
    RAISE EXCEPTION 'Service role required' USING ERRCODE='42501';
  END IF;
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

  IF p_ip_hash IS NOT NULL AND length(p_ip_hash)=64 THEN
    SELECT count(*)::integer INTO v_ip_count
    FROM public.invite_win_attributions
    WHERE campaign_id=v_campaign.id AND ip_hash=p_ip_hash AND status<>'rejected';
    IF v_ip_count >= 9 THEN
      v_risk_score := 40;
      v_risk_flags := ARRAY['shared_ip_cluster'];
    ELSIF v_ip_count >= 4 THEN
      v_risk_score := 20;
      v_risk_flags := ARRAY['shared_ip_cluster'];
    END IF;
  END IF;

  INSERT INTO public.invite_win_attributions(
    campaign_id,inviter_user_id,device_hash,install_begin_at,referrer_click_at,
    integrity_verdict,app_recognition_verdict,licensing_verdict,source,ip_hash,
    risk_score,risk_flags,status
  ) VALUES (
    v_campaign.id,p_inviter_user_id,p_device_hash,p_install_begin_at,p_referrer_click_at,
    p_integrity_verdict,p_app_recognition_verdict,p_licensing_verdict,
    COALESCE(NULLIF(p_source,''),'play_install_referrer'),p_ip_hash,
    v_risk_score,v_risk_flags,'installed'
  ) ON CONFLICT (device_hash) DO NOTHING RETURNING id INTO v_id;

  IF v_id IS NULL THEN RETURN jsonb_build_object('success',false,'status','device_already_attributed'); END IF;
  RETURN jsonb_build_object(
    'success',true,'status','install_attributed','attribution_id',v_id,
    'campaign_id',v_campaign.id,'risk_score',v_risk_score,'risk_flags',to_jsonb(v_risk_flags)
  );
END;
$$;

REVOKE ALL ON FUNCTION public.invite_win_capture_install(uuid,text,timestamptz,timestamptz,text,text,text,text,text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.invite_win_capture_install(uuid,text,timestamptz,timestamptz,text,text,text,text,text) TO service_role;

COMMIT;