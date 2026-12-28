-- Banterlore production security audit follow-up.
-- Repository-only migration. Apply only after staging validation and review.
-- No production execution is authorized by this repair task.

BEGIN;

-- Remove every permissive SELECT policy on the affected tables before rebuilding
-- a single visibility-aware policy. This avoids PostgreSQL's permissive-policy OR.
DO $$
DECLARE r record;
BEGIN
  FOR r IN
    SELECT schemaname, tablename, policyname
    FROM pg_policies
    WHERE schemaname = 'public'
      AND tablename IN ('profiles','comments','groups','post_views','reactions','reposts','follows')
      AND cmd = 'SELECT'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON %I.%I',
                   r.policyname, r.schemaname, r.tablename);
  END LOOP;
END $$;

-- Profiles: only public profiles, the authenticated owner, or platform admins.
-- Column grants remain the second layer protecting phone, DOB, device and FCM data.
CREATE POLICY profiles_select_visibility_aware
ON public.profiles FOR SELECT TO anon, authenticated
USING (
  COALESCE(is_public, false)
  OR (auth.uid() IS NOT NULL AND user_id = auth.uid())
  OR (auth.uid() IS NOT NULL AND id = auth.uid())
  OR (auth.uid() IS NOT NULL AND public.is_platform_admin())
);

-- RPC must not disclose a private profile to an unrelated caller.
DO $$
DECLARE v_def text; v_old text :=
  'WHERE (p.user_id = _user_id OR p.id = _user_id)';
v_new text :=
  'WHERE (p.user_id = _user_id OR p.id = _user_id)
    AND (COALESCE(p.is_public, false)
      OR (auth.uid() IS NOT NULL AND (p.user_id = auth.uid() OR p.id = auth.uid()))
      OR (auth.uid() IS NOT NULL AND public.is_platform_admin()))';
BEGIN
  SELECT pg_get_functiondef('public.get_public_profile(uuid)'::regprocedure) INTO v_def;
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'get_public_profile definition changed; review migration before applying';
  END IF;
  EXECUTE replace(v_def, v_old, v_new);
END $$;

-- Comments inherit visibility from their parent post/song/story/chapter.
CREATE POLICY comments_select_visible_parent
ON public.comments FOR SELECT TO anon, authenticated
USING (
  public.can_view_comment_target(to_jsonb(comments))
  OR (auth.uid() IS NOT NULL AND public.is_moderator_user())
);

-- Public group discovery remains available. Private groups are visible only to
-- members, creators, administrators, and platform administrators.
CREATE POLICY groups_select_public_or_member
ON public.groups FOR SELECT TO anon, authenticated
USING (
  (COALESCE(is_public, NOT COALESCE(is_private, false)) AND NOT COALESCE(is_private, false))
  OR (auth.uid() IS NOT NULL AND created_by = auth.uid())
  OR (auth.uid() IS NOT NULL AND public.is_platform_admin())
  OR (auth.uid() IS NOT NULL AND EXISTS (
    SELECT 1 FROM public.group_members gm
    WHERE gm.group_id = groups.id AND gm.user_id = auth.uid()
  ))
  OR (auth.uid() IS NOT NULL AND public.is_group_admin(id::text))
);

-- No direct table access to raw view events. Revoke every table-level
-- privilege (including TRUNCATE, REFERENCES and TRIGGER, which RLS does not
-- protect) from client roles. SECURITY DEFINER RPCs remain the supported path.
REVOKE ALL PRIVILEGES ON TABLE public.post_views FROM PUBLIC, anon, authenticated;
REVOKE SELECT (id, post_id, user_id, ip_hash, created_at, viewer_id, device_id, post_type, owner_id, is_boosted, boost_id)
ON TABLE public.post_views FROM PUBLIC, anon, authenticated;
-- Event writes must go through SECURITY DEFINER record_post_view RPCs, which
-- derive authenticated viewer identity from auth.uid() and ignore supplied viewer IDs.
REVOKE INSERT ON TABLE public.post_views FROM PUBLIC, anon, authenticated;
DROP POLICY IF EXISTS bl_post_views_insert_any ON public.post_views;
DROP POLICY IF EXISTS bl_post_views_select_all ON public.post_views;
DROP POLICY IF EXISTS post_views_select_all ON public.post_views;

-- Reaction and repost rows follow the visibility of their target content.
CREATE POLICY reactions_select_visible_target
ON public.reactions FOR SELECT TO anon, authenticated
USING (public.can_view_reaction_target(content_type, content_id::text));

CREATE POLICY reposts_select_visible_target
ON public.reposts FOR SELECT TO anon, authenticated
USING (
  (post_id IS NOT NULL AND public.can_view_post(post_id::text))
  OR (song_id IS NOT NULL AND public.can_view_song(song_id::text))
);

-- Follow graph rows are visible only when the followed profile's content/list is
-- visible. Owners can always inspect their own outgoing/incoming relationships.
CREATE POLICY follows_select_visible_relationship
ON public.follows FOR SELECT TO anon, authenticated
USING (
  public.can_view_profile_content(following_id::text)
  OR (auth.uid() IS NOT NULL AND (
    public.is_banterlore_owner(follower_id::text)
    OR public.is_banterlore_owner(following_id::text)
  ))
);

-- Requesters may cancel via DELETE (pending only). They cannot update status.
-- Approval/decline is reserved to group admins and the creator.
DROP POLICY IF EXISTS group_join_requests_update_admin ON public.group_join_requests;
CREATE POLICY group_join_requests_update_admin_only
ON public.group_join_requests FOR UPDATE TO authenticated
USING (
  auth.uid() IS NOT NULL
  AND (
    EXISTS (SELECT 1 FROM public.groups g
            WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid())
    OR public.is_group_admin(group_id::text)
    OR public.is_platform_admin()
  )
)
WITH CHECK (
  auth.uid() IS NOT NULL
  AND (
    EXISTS (SELECT 1 FROM public.groups g
            WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid())
    OR public.is_group_admin(group_id::text)
    OR public.is_platform_admin()
  )
);

DROP POLICY IF EXISTS group_join_requests_delete_self_or_admin ON public.group_join_requests;
CREATE POLICY group_join_requests_delete_self_or_admin
ON public.group_join_requests FOR DELETE TO authenticated
USING (
  (user_id = auth.uid() AND status IN ('pending','requested'))
  OR EXISTS (SELECT 1 FROM public.groups g
             WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid())
  OR public.is_group_admin(group_id::text)
  OR public.is_platform_admin()
);

-- The RPC independently enforces the same admin-only rule (RLS is not enough
-- for SECURITY DEFINER code) and refuses self-approval or non-pending requests.
DO $$
DECLARE v_def text; v_old text; v_new text;
BEGIN
  SELECT pg_get_functiondef('public.approve_group_join_request(uuid)'::regprocedure) INTO v_def;
  v_old := 'SELECT group_id, user_id
  INTO v_group_id, v_user_id
  FROM public.group_join_requests
  WHERE id = p_request_id;';
  v_new := 'SELECT group_id, user_id
  INTO v_group_id, v_user_id
  FROM public.group_join_requests
  WHERE id = p_request_id AND status IN (''pending'',''requested'');
  
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION ''Authentication required'';
  END IF;';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'approve_group_join_request definition changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);
  v_old := 'IF NOT COALESCE(v_is_admin, false) THEN';
  v_new := 'IF v_user_id = auth.uid() THEN
    RAISE EXCEPTION ''Requesters cannot approve their own membership request'';
  END IF;

  IF NOT COALESCE(v_is_admin, false) THEN';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'approve_group_join_request admin check not found';
  END IF;
  EXECUTE replace(v_def, v_old, v_new);
END $$;

-- Trending ignores caller-supplied viewer identity. It also excludes unpublished,
-- unapproved and otherwise non-viewable posts from both ranking and hashtag input.
DO $$
DECLARE v_def text; v_old text; v_new text;
BEGIN
  SELECT pg_get_functiondef(
    'public.get_dynamic_trending_bundle(uuid,uuid[])'::regprocedure
  ) INTO v_def;

  v_old := 'v_uid := COALESCE(p_viewer_id, auth.uid());';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'Trending viewer assignment changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, 'v_uid := auth.uid();');

  v_old := 'WHERE COALESCE(up.moderation_status, ''approved'') <> ''deleted''
      AND COALESCE(up.caption, '''') <> ''[deleted]''';
  v_new := 'WHERE COALESCE(up.is_published, false) = true
      AND COALESCE(up.moderation_status, ''approved'') = ''approved''
      AND COALESCE(up.is_muted, false) = false
      AND COALESCE(up.caption, '''') <> ''[deleted]''
      AND public.can_view_post(up.id::text)';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'Trending post filter changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := 'WHERE COALESCE(up.moderation_status, ''approved'') <> ''deleted''
  ),';
  v_new := 'WHERE COALESCE(up.is_published, false) = true
      AND COALESCE(up.moderation_status, ''approved'') = ''approved''
      AND COALESCE(up.is_muted, false) = false
      AND public.can_view_post(up.id::text)
  ),';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'Trending hashtag source filter changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := 'WHERE COALESCE(g.is_private, false) = false';
  v_new := 'WHERE COALESCE(g.is_private, false) = false
        AND COALESCE(g.is_public, true) = true';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'Trending group visibility filter changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := 'WHERE COALESCE(NULLIF(trim(p.display_name), ''''), p.username) IS NOT NULL';
  v_new := 'WHERE COALESCE(NULLIF(trim(p.display_name), ''''), p.username) IS NOT NULL
        AND COALESCE(p.is_public, false) = true';
  IF position(v_old in v_def) = 0 THEN
    RAISE EXCEPTION 'Trending creator search visibility filter changed; review migration';
  END IF;
  EXECUTE replace(v_def, v_old, v_new);
END $$;

-- can_view_post must reject unpublished content for everyone except its owner/admin.
DO $$
DECLARE v_def text; v_old text; v_new text;
BEGIN
  SELECT pg_get_functiondef('public.can_view_post(text)'::regprocedure) INTO v_def;
  v_old := '  v_mod_status text;';
  v_new := '  v_mod_status text;
  v_is_published boolean;';
  IF position(v_old in v_def)=0 THEN
    RAISE EXCEPTION 'can_view_post declaration changed; review migration';
  END IF;
  v_def := replace(v_def,v_old,v_new);
  v_old := '  SELECT up.user_id::text, COALESCE(up.moderation_status, ''approved'')
  INTO v_user_id, v_mod_status';
  v_new := '  SELECT up.user_id::text, COALESCE(up.moderation_status, ''approved''), COALESCE(up.is_published, false)
  INTO v_user_id, v_mod_status, v_is_published';
  IF position(v_old in v_def)=0 THEN
    RAISE EXCEPTION 'can_view_post lookup changed; review migration';
  END IF;
  v_def := replace(v_def,v_old,v_new);
  v_old := '  IF v_mod_status <> ''approved'' THEN';
  v_new := '  IF NOT v_is_published THEN
    RETURN false;
  END IF;

  IF v_mod_status <> ''approved'' THEN';
  IF position(v_old in v_def)=0 THEN
    RAISE EXCEPTION 'can_view_post moderation check changed; review migration';
  END IF;
  EXECUTE replace(v_def,v_old,v_new);
END $$;

-- Existing batch-count RPC must not reveal engagement counts for private content.
DO $$
DECLARE v_def text; v_old text; v_new text;
BEGIN
  SELECT pg_get_functiondef(
    'public.get_posts_view_counts(uuid[])'::regprocedure
  ) INTO v_def;
  v_old := '  FROM ids
  LEFT JOIN public.user_posts up ON up.id = ids.pid';
  v_new := '  FROM ids
  LEFT JOIN public.user_posts up ON up.id = ids.pid
  WHERE public.can_view_post(ids.pid::text)
     OR public.can_view_song(ids.pid::text)';
  IF position(v_old in v_def)=0 THEN
    RAISE EXCEPTION 'get_posts_view_counts query changed; review migration';
  END IF;
  EXECUTE replace(v_def,v_old,v_new);
END $$;

-- The verification badge RPC has an internal admin check; also remove unnecessary
-- anonymous execution so the public API surface matches its intended caller.
REVOKE ALL ON FUNCTION public.admin_set_verification_badge(uuid,boolean,text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.admin_set_verification_badge(uuid,boolean,text) TO authenticated;

-- Public aggregate only; raw viewer/device/IP columns remain inaccessible.
CREATE OR REPLACE FUNCTION public.get_post_view_count(p_post_id uuid)
RETURNS bigint
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF p_post_id IS NULL OR NOT public.can_view_post(p_post_id::text) THEN
    RETURN 0;
  END IF;
  RETURN (SELECT count(*)::bigint FROM public.post_views WHERE post_id = p_post_id);
END;
$$;
REVOKE ALL ON FUNCTION public.get_post_view_count(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_post_view_count(uuid) TO anon, authenticated;

-- Harden the three mutable-search-path functions flagged by the live advisor.
DO $$
DECLARE r record;
BEGIN
  FOR r IN
    SELECT p.oid::regprocedure AS signature
    FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
    WHERE n.nspname='public'
      AND p.proname IN ('format_grouped_actors','toggle_follow','get_follow_counts')
  LOOP
    EXECUTE format('ALTER FUNCTION %s SET search_path = public, pg_temp', r.signature);
  END LOOP;
END $$;

-- Keep the administrative approval RPC out of anon/PUBLIC execution.
REVOKE ALL ON FUNCTION public.approve_group_join_request(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.approve_group_join_request(uuid) TO authenticated;

COMMIT;
