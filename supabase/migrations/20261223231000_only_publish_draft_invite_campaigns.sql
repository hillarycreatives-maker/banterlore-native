BEGIN;
CREATE OR REPLACE FUNCTION public.invite_win_publish_campaign(p_campaign_id uuid)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE v_start timestamptz := now();
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF EXISTS(SELECT 1 FROM public.invite_win_campaigns WHERE status='published') THEN
    RAISE EXCEPTION 'Another Invite & Win campaign is already published';
  END IF;
  UPDATE public.invite_win_campaigns SET status='published',starts_at=v_start,ends_at=v_start+interval '60 days',
    published_by=auth.uid(),updated_at=now()
  WHERE id=p_campaign_id AND status='draft';
  IF NOT FOUND THEN RAISE EXCEPTION 'Campaign not found or cannot be published'; END IF;
  INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),'invite_win_published','invite_win_campaign',p_campaign_id,jsonb_build_object('starts_at',v_start,'ends_at',v_start+interval '60 days'));
  RETURN jsonb_build_object('success',true,'campaign_id',p_campaign_id,'starts_at',v_start,'ends_at',v_start+interval '60 days');
END;
$function$;
REVOKE ALL ON FUNCTION public.invite_win_publish_campaign(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.invite_win_publish_campaign(uuid) TO authenticated;
COMMIT;