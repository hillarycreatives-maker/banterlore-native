-- can_view_song is used by public RLS policies as a visibility predicate.
-- It must respect the caller's row-level visibility instead of bypassing RLS.
BEGIN;

CREATE OR REPLACE FUNCTION public.can_view_song(p_song_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY INVOKER
SET search_path = ''
AS $function$
DECLARE
  v_rec jsonb;
  v_user_id text;
  v_active boolean;
  v_status text;
BEGIN
  IF p_song_id IS NULL
     OR pg_catalog.btrim(p_song_id) = ''
     OR pg_catalog.to_regclass('public.posted_songs') IS NULL THEN
    RETURN false;
  END IF;

  SELECT pg_catalog.to_jsonb(ps)
    INTO v_rec
  FROM public.posted_songs AS ps
  WHERE ps.id::text = p_song_id
  LIMIT 1;

  IF v_rec IS NULL THEN
    RETURN false;
  END IF;

  v_user_id := v_rec->>'user_id';
  IF auth.uid() IS NOT NULL
     AND (public.is_banterlore_owner(v_user_id) OR public.is_platform_admin()) THEN
    RETURN true;
  END IF;

  IF v_user_id IS NOT NULL
     AND auth.uid() IS NOT NULL
     AND public.is_blocked_between_caller(v_user_id) THEN
    RETURN false;
  END IF;

  v_active := COALESCE((v_rec->>'is_active')::boolean, true);
  v_status := COALESCE(v_rec->>'moderation_status', 'approved');
  RETURN v_active AND v_status = 'approved';
END;
$function$;

REVOKE ALL ON FUNCTION public.can_view_song(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_song(text) TO anon, authenticated, service_role;

COMMIT;
