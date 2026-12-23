BEGIN;
CREATE OR REPLACE FUNCTION public.get_own_private_profile()
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_row jsonb;
BEGIN
  IF auth.uid() IS NULL THEN RETURN NULL; END IF;
  SELECT jsonb_build_object(
    'user_id',p.user_id,
    'username',p.username,
    'display_name',p.display_name,
    'phone_number',to_jsonb(p)->>'phone_number',
    'date_of_birth',to_jsonb(p)->>'date_of_birth',
    'verified_legal_name',to_jsonb(p)->>'verified_legal_name',
    'verified_at',to_jsonb(p)->>'verified_at',
    'name_last_changed_at',to_jsonb(p)->>'name_last_changed_at'
  ) INTO v_row
  FROM public.profiles p WHERE p.user_id=auth.uid() LIMIT 1;
  RETURN v_row;
END;
$$;
REVOKE ALL ON FUNCTION public.get_own_private_profile() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.get_own_private_profile() TO authenticated;
REVOKE ALL ON FUNCTION public.get_own_date_of_birth() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.get_own_date_of_birth() TO authenticated;

-- The new attribution system still uses the protected device hash, but no longer writes to the retired invite ledger.
CREATE OR REPLACE FUNCTION public.link_user_device_hash(p_device_hash text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_uid uuid:=auth.uid();v_hash text:=trim(COALESCE(p_device_hash,''));
BEGIN
  IF v_uid IS NULL THEN RETURN jsonb_build_object('success',false,'error','Authentication required'); END IF;
  IF v_hash='' OR length(v_hash)<>64 OR v_hash !~ '^[a-fA-F0-9]{64}$' THEN
    RETURN jsonb_build_object('success',false,'error','Invalid device hash');
  END IF;
  PERFORM set_config('app.bypass_profile_guard','on',true);
  UPDATE public.profiles SET device_hash=v_hash
  WHERE user_id=v_uid AND (device_hash IS NULL OR device_hash='');
  IF NOT FOUND AND NOT EXISTS(SELECT 1 FROM public.profiles WHERE user_id=v_uid AND device_hash=v_hash) THEN
    RETURN jsonb_build_object('success',false,'error','This account is already linked to a different device');
  END IF;
  RETURN jsonb_build_object('success',true);
END;
$$;
REVOKE ALL ON FUNCTION public.link_user_device_hash(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.link_user_device_hash(text) TO authenticated;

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
COMMIT;