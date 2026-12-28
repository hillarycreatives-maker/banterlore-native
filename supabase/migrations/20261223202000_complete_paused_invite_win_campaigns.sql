CREATE OR REPLACE FUNCTION public.expire_invite_win_campaigns()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  UPDATE public.invite_win_campaigns SET status='completed',updated_at=now()
  WHERE status IN ('published','paused') AND ends_at IS NOT NULL AND ends_at<=now();
  GET DIAGNOSTICS v_count=ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.expire_invite_win_campaigns() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.expire_invite_win_campaigns() TO service_role;