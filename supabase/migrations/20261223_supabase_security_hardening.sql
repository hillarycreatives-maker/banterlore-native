-- Banterlore production security hardening.
-- Reconciled against the live production schema and function definitions.
-- This file is a repository migration only; it does not execute itself.

BEGIN;

-- Remove permissive SELECT policies that otherwise OR-bypass the scoped policies.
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
END
$$;

-- Profiles remain discoverable under the existing NULL-is-public convention.
-- Sensitive profile columns are already protected by column-level SELECT grants;
-- do not revoke UPDATE/INSERT columns used by the app's profile-edit flow.
CREATE POLICY profiles_select_visibility_aware
ON public.profiles FOR SELECT TO anon, authenticated
USING (
  COALESCE(is_public, true)
  OR (auth.uid() IS NOT NULL AND (user_id = auth.uid() OR id = auth.uid()))
  OR (auth.uid() IS NOT NULL AND public.is_platform_admin())
);

-- The profile RPC must enforce the same row visibility as direct profile reads.
DO $$
DECLARE
  v_def text;
  v_old text := 'WHERE (p.user_id = _user_id OR p.id = _user_id)';
  v_new text := 'WHERE (p.user_id = _user_id OR p.id = _user_id)
    AND (COALESCE(p.is_public, true)
      OR (auth.uid() IS NOT NULL AND (p.user_id = auth.uid() OR p.id = auth.uid()))
      OR (auth.uid() IS NOT NULL AND public.is_platform_admin()))';
BEGIN
  SELECT pg_get_functiondef('public.get_public_profile(uuid)'::regprocedure)
  INTO v_def;

  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'get_public_profile definition changed; review migration';
  END IF;

  EXECUTE replace(v_def, v_old, v_new);
END
$$;

-- Comments inherit visibility from their post/song/story/chapter target.
CREATE POLICY comments_select_visible_parent
ON public.comments FOR SELECT TO anon, authenticated
USING (
  public.can_view_comment_target(to_jsonb(comments))
  OR (auth.uid() IS NOT NULL AND public.is_moderator_user())
);

-- Public groups are discoverable; private groups are visible to their members,
-- creators, and platform admins only.
CREATE POLICY groups_select_public_or_member
ON public.groups FOR SELECT TO anon, authenticated
USING (
  (COALESCE(is_public, false) AND NOT COALESCE(is_private, false))
  OR (auth.uid() IS NOT NULL AND created_by = auth.uid())
  OR (auth.uid() IS NOT NULL AND public.is_platform_admin())
  OR (auth.uid() IS NOT NULL AND EXISTS (
    SELECT 1 FROM public.group_members gm
    WHERE gm.group_id = groups.id AND gm.user_id = auth.uid()
  ))
);

-- Raw view-event rows contain viewer/device identifiers and are never read or
-- written directly by client roles. Existing SECURITY DEFINER RPCs remain the
-- supported interface; get_posts_view_counts retains its post/song/chapter logic.
REVOKE ALL PRIVILEGES ON TABLE public.post_views FROM PUBLIC, anon, authenticated;
REVOKE SELECT (id, post_id, user_id, ip_hash, created_at, viewer_id, device_id,
               post_type, owner_id, is_boosted, boost_id)
ON TABLE public.post_views FROM PUBLIC, anon, authenticated;
DROP POLICY IF EXISTS bl_post_views_insert_any ON public.post_views;
DROP POLICY IF EXISTS bl_post_views_select_all ON public.post_views;
DROP POLICY IF EXISTS post_views_select_all ON public.post_views;

-- Reactions follow target visibility. Platform admins may inspect non-DM
-- reactions, but cannot bypass direct-message participant privacy.
CREATE POLICY reactions_select_visible_target
ON public.reactions FOR SELECT TO anon, authenticated
USING (
  public.can_view_reaction_target(content_type, content_id::text)
  OR (
    auth.uid() IS NOT NULL
    AND lower(COALESCE(content_type, '')) <> 'direct_message'
    AND public.is_platform_admin()
  )
);

-- Reposts follow the visibility of their post/song target. Moderators retain
-- their existing authenticated moderation visibility.
CREATE POLICY reposts_select_visible_target
ON public.reposts FOR SELECT TO anon, authenticated
USING (
  (post_id IS NOT NULL AND public.can_view_post(post_id::text))
  OR (song_id IS NOT NULL AND public.can_view_song(song_id::text))
  OR (auth.uid() IS NOT NULL AND public.is_moderator_user())
);

-- A user may inspect relationships involving their own auth user or profile ID.
-- Other rows are visible only when the followed profile is publicly viewable.
CREATE POLICY follows_select_visible_relationship
ON public.follows FOR SELECT TO anon, authenticated
USING (
  public.can_view_profile_content(following_id::text)
  OR (
    auth.uid() IS NOT NULL
    AND (
      follower_id = auth.uid()
      OR following_id = auth.uid()
      OR EXISTS (
        SELECT 1 FROM public.profiles p
        WHERE p.user_id = auth.uid()
          AND (p.id = follows.follower_id OR p.id = follows.following_id)
      )
    )
  )
);

-- Only the group creator, an actual group admin, or a platform admin can update
-- a join request. The requester can cancel only their own pending request.
DROP POLICY IF EXISTS group_join_requests_update_admin ON public.group_join_requests;
DROP POLICY IF EXISTS group_join_requests_update_admin_only ON public.group_join_requests;
CREATE POLICY group_join_requests_update_admin_only
ON public.group_join_requests FOR UPDATE TO authenticated
USING (
  auth.uid() IS NOT NULL
  AND (
    EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = group_join_requests.group_id
        AND gm.user_id = auth.uid()
        AND (gm.role = 'admin' OR gm.is_admin = true)
    )
    OR public.is_platform_admin()
  )
)
WITH CHECK (
  auth.uid() IS NOT NULL
  AND (
    EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = group_join_requests.group_id
        AND gm.user_id = auth.uid()
        AND (gm.role = 'admin' OR gm.is_admin = true)
    )
    OR public.is_platform_admin()
  )
);

DROP POLICY IF EXISTS group_join_requests_delete_self_or_admin ON public.group_join_requests;
CREATE POLICY group_join_requests_delete_self_or_admin
ON public.group_join_requests FOR DELETE TO authenticated
USING (
  (user_id = auth.uid() AND status IN ('pending','requested'))
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
  )
  OR EXISTS (
    SELECT 1 FROM public.group_members gm
    WHERE gm.group_id = group_join_requests.group_id
      AND gm.user_id = auth.uid()
      AND (gm.role = 'admin' OR gm.is_admin = true)
  )
  OR public.is_platform_admin()
);

-- Replace the live SECURITY DEFINER implementation directly. The live helper
-- is_group_admin() does not represent ordinary group-member admins, so the RPC
-- checks group_members.role/is_admin itself. Lock the pending request to prevent
-- concurrent approvals, and never allow a requester to approve their own request.
CREATE OR REPLACE FUNCTION public.approve_group_join_request(p_request_id uuid)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
DECLARE
  v_group_id uuid;
  v_user_id uuid;
  v_is_admin boolean := false;
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required';
  END IF;

  SELECT r.group_id, r.user_id
  INTO v_group_id, v_user_id
  FROM public.group_join_requests r
  WHERE r.id = p_request_id
    AND r.status IN ('pending', 'requested')
  FOR UPDATE;

  IF NOT FOUND THEN
    RETURN false;
  END IF;

  IF v_user_id = auth.uid() THEN
    RAISE EXCEPTION 'Requesters cannot approve their own membership request';
  END IF;

  SELECT (
    EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = v_group_id AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = v_group_id
        AND gm.user_id = auth.uid()
        AND (gm.role = 'admin' OR gm.is_admin = true)
    )
    OR public.is_platform_admin()
  )
  INTO v_is_admin;

  IF NOT COALESCE(v_is_admin, false) THEN
    RAISE EXCEPTION 'Only group admins can approve join requests';
  END IF;

  INSERT INTO public.group_members (group_id, user_id, role)
  VALUES (v_group_id, v_user_id, 'member')
  ON CONFLICT DO NOTHING;

  UPDATE public.group_join_requests
  SET status = 'approved', updated_at = now()
  WHERE id = p_request_id
    AND status IN ('pending', 'requested');

  RETURN FOUND;
END;
$function$;

-- Trending must derive viewer identity from the JWT, never from p_viewer_id.
-- Restrict post ranking and hashtag extraction to published, approved, unmuted,
-- actually viewable posts. Also retain public-only group/creator discovery.
DO $$
DECLARE
  v_def text;
  v_old text;
  v_new text;
BEGIN
  SELECT pg_get_functiondef(
    'public.get_dynamic_trending_bundle(uuid,uuid[])'::regprocedure
  ) INTO v_def;

  v_old := 'v_uid := COALESCE(p_viewer_id, auth.uid());';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'Trending viewer assignment changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, 'v_uid := auth.uid();');

  v_old := 'WHERE COALESCE(up.moderation_status, ''approved'') <> ''deleted''';
  v_new := 'WHERE COALESCE(up.is_published, false) = true
      AND COALESCE(up.moderation_status, ''approved'') = ''approved''
      AND COALESCE(up.is_muted, false) = false
      AND public.can_view_post(up.id::text)';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'Trending post/hashtag source filter changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := 'WHERE COALESCE(g.is_private, false) = false';
  v_new := 'WHERE COALESCE(g.is_private, false) = false
        AND COALESCE(g.is_public, false) = true';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'Trending group visibility filter changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := 'WHERE COALESCE(NULLIF(trim(p.display_name), ''''), p.username) IS NOT NULL';
  v_new := 'WHERE COALESCE(NULLIF(trim(p.display_name), ''''), p.username) IS NOT NULL
        AND COALESCE(p.is_public, true) = true';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'Trending creator visibility filter changed; review migration';
  END IF;

  EXECUTE replace(v_def, v_old, v_new);
END
$$;

-- can_view_post hides unpublished posts from everyone except the owner/admin.
-- Keep the live moderation and profile-visibility checks intact.
DO $$
DECLARE
  v_def text;
  v_old text;
  v_new text;
BEGIN
  SELECT pg_get_functiondef('public.can_view_post(text)'::regprocedure)
  INTO v_def;

  v_old := '  v_mod_status text;';
  v_new := '  v_mod_status text;
  v_is_published boolean;';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'can_view_post declaration changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := '  SELECT up.user_id::text, COALESCE(up.moderation_status, ''approved'')
  INTO v_user_id, v_mod_status';
  v_new := '  SELECT up.user_id::text, COALESCE(up.moderation_status, ''approved''), COALESCE(up.is_published, false)
  INTO v_user_id, v_mod_status, v_is_published';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'can_view_post lookup changed; review migration';
  END IF;
  v_def := replace(v_def, v_old, v_new);

  v_old := '  IF v_mod_status <> ''approved'' THEN';
  v_new := '  IF NOT v_is_published THEN
    RETURN false;
  END IF;

  IF v_mod_status <> ''approved'' THEN';
  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'can_view_post moderation check changed; review migration';
  END IF;

  EXECUTE replace(v_def, v_old, v_new);
END
$$;

-- IMPORTANT: do not rewrite get_posts_view_counts or get_post_view_count here.
-- Production already has a visibility-filtered batch RPC that preserves the
-- max(stored post views, song plays, song views, raw event count) semantics and
-- supports posts, songs, and chapters. Replacing it with raw post_views COUNT
-- would regress existing app behavior.

-- The badge-management RPC has an internal admin check; remove anonymous/public
-- execution while retaining authenticated admin use.
REVOKE ALL ON FUNCTION public.admin_set_verification_badge(uuid,boolean,text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.admin_set_verification_badge(uuid,boolean,text) TO authenticated;

-- Keep mutable-search-path helper functions pinned to a safe search path.
DO $$
DECLARE r record;
BEGIN
  FOR r IN
    SELECT p.oid::regprocedure AS signature
    FROM pg_proc p
    JOIN pg_namespace n ON n.oid = p.pronamespace
    WHERE n.nspname = 'public'
      AND p.proname IN ('format_grouped_actors','toggle_follow','get_follow_counts')
  LOOP
    EXECUTE format('ALTER FUNCTION %s SET search_path = public, pg_temp', r.signature);
  END LOOP;
END
$$;

REVOKE ALL ON FUNCTION public.approve_group_join_request(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.approve_group_join_request(uuid) TO authenticated;

COMMIT;
