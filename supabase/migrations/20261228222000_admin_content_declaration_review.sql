BEGIN;
CREATE OR REPLACE FUNCTION public.badge_admin_get_recent_content_declarations()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_uid uuid:=auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;
  RETURN COALESCE((
    SELECT jsonb_agg(to_jsonb(x) ORDER BY x.declared_at DESC)
    FROM (
      SELECT d.id,d.post_id,d.user_id,p.username,p.display_name,
        post.post_type,LEFT(COALESCE(post.caption,''),300) AS caption,
        d.content_origin,d.ai_details,d.rights_basis,d.rights_details,
        d.ownership_confirmed,d.watermark_free_confirmed,
        d.declaration_version,d.declared_at
      FROM public.creator_content_declarations d
      LEFT JOIN public.profiles p ON p.user_id=d.user_id
      LEFT JOIN public.user_posts post ON post.id=d.post_id
      ORDER BY d.declared_at DESC LIMIT 200
    ) x
  ),'[]'::jsonb);
END;
$$;
REVOKE ALL ON FUNCTION public.badge_admin_get_recent_content_declarations() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_get_recent_content_declarations() TO authenticated;
COMMIT;
