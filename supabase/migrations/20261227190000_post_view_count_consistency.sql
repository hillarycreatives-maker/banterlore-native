-- Banterlore post-view consistency repair.
-- Keeps the established 1s/1.5s client dwell thresholds and 30-minute
-- per-viewer/device server cooldown. video_view_events remains a separate
-- watch-time ledger and is never added to post-view totals.

BEGIN;

-- The original post_views foreign key only allowed user_posts IDs. Songs are
-- first-class viewable content too, so the canonical ledger must support IDs
-- from either user_posts or posted_songs. The recorder below validates targets.
ALTER TABLE public.post_views
  ADD COLUMN IF NOT EXISTS viewer_id uuid,
  ADD COLUMN IF NOT EXISTS device_id text,
  ADD COLUMN IF NOT EXISTS post_type text DEFAULT 'post',
  ADD COLUMN IF NOT EXISTS owner_id uuid,
  ADD COLUMN IF NOT EXISTS is_boosted boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS boost_id uuid;

ALTER TABLE public.post_views
  DROP CONSTRAINT IF EXISTS post_views_post_id_fkey;

CREATE INDEX IF NOT EXISTS idx_post_views_post_created
  ON public.post_views (post_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_post_views_post_viewer_created
  ON public.post_views (post_id, viewer_id, created_at DESC)
  WHERE viewer_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_post_views_post_device_created
  ON public.post_views (post_id, device_id, created_at DESC)
  WHERE viewer_id IS NULL AND device_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_post_views_owner_created
  ON public.post_views (owner_id, created_at DESC);

-- Preserve the old ON DELETE CASCADE behavior after removing the single-table FK.
CREATE OR REPLACE FUNCTION public.handle_post_view_content_delete()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
  DELETE FROM public.post_views WHERE post_id = OLD.id;
  RETURN OLD;
END;
$function$;

DROP TRIGGER IF EXISTS trg_delete_post_views_with_user_post ON public.user_posts;
CREATE TRIGGER trg_delete_post_views_with_user_post
AFTER DELETE ON public.user_posts
FOR EACH ROW EXECUTE FUNCTION public.handle_post_view_content_delete();

DROP TRIGGER IF EXISTS trg_delete_post_views_with_posted_song ON public.posted_songs;
CREATE TRIGGER trg_delete_post_views_with_posted_song
AFTER DELETE ON public.posted_songs
FOR EACH ROW EXECUTE FUNCTION public.handle_post_view_content_delete();

DROP TRIGGER IF EXISTS trg_delete_post_views_with_chapter ON public.chapters;
CREATE TRIGGER trg_delete_post_views_with_chapter
AFTER DELETE ON public.chapters
FOR EACH ROW EXECUTE FUNCTION public.handle_post_view_content_delete();

-- One canonical recording path. Viewer identity is derived from auth.uid();
-- caller-supplied viewer IDs and boost flags are deliberately ignored.
CREATE OR REPLACE FUNCTION public.record_post_view(
  p_post_id text,
  p_viewer_id uuid DEFAULT NULL,
  p_device_id text DEFAULT NULL,
  p_post_type text DEFAULT 'post',
  p_is_boosted boolean DEFAULT false
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_viewer uuid := auth.uid();
  v_owner uuid;
  v_post_id text;
  v_device text;
  v_type text;
  v_is_song boolean := false;
  v_is_chapter boolean := false;
  v_lock_key bigint;
  v_new_views bigint := 0;
BEGIN
  v_post_id := NULLIF(pg_catalog.btrim(COALESCE(p_post_id, '')), '');
  IF v_post_id IS NULL OR pg_catalog.length(v_post_id) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'invalid_post');
  END IF;

  v_device := NULLIF(pg_catalog.btrim(COALESCE(p_device_id, '')), '');
  IF v_device IS NOT NULL AND pg_catalog.length(v_device) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'invalid_device');
  END IF;

  IF v_viewer IS NULL AND v_device IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'identity_required');
  END IF;

  v_type := COALESCE(NULLIF(pg_catalog.btrim(COALESCE(p_post_type, '')), ''), 'post');

  IF v_type = 'chapter' THEN
    SELECT st.author_id INTO v_owner
    FROM public.chapters c
    JOIN public.stories st ON st.id = c.story_id
    WHERE c.id::text = v_post_id
    FOR KEY SHARE OF c, st;
    v_is_chapter := FOUND;
  END IF;

  IF NOT v_is_chapter AND v_type IN ('song', 'song_clip') THEN
    SELECT ps.user_id INTO v_owner
    FROM public.posted_songs ps
    WHERE ps.id::text = v_post_id
    FOR KEY SHARE;
    v_is_song := FOUND;
    IF v_is_song THEN
      v_type := 'song';
    END IF;
  END IF;

  IF v_owner IS NULL AND NOT v_is_chapter THEN
    SELECT up.user_id INTO v_owner
    FROM public.user_posts up
    WHERE up.id::text = v_post_id
    FOR KEY SHARE;
    IF v_owner IS NOT NULL THEN
      v_is_song := false;
      IF v_type IN ('song', 'song_clip') THEN
        v_type := 'post';
      END IF;
    END IF;
  END IF;

  IF v_owner IS NULL AND NOT v_is_song AND NOT v_is_chapter THEN
    SELECT ps.user_id INTO v_owner
    FROM public.posted_songs ps
    WHERE ps.id::text = v_post_id
    FOR KEY SHARE;
    v_is_song := FOUND;
    IF v_is_song THEN
      v_type := 'song';
    END IF;
  END IF;

  IF v_owner IS NULL AND NOT v_is_chapter THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'post_not_found');
  END IF;

  IF (v_is_song AND NOT public.can_view_song(v_post_id))
     OR (v_is_chapter AND NOT public.can_view_chapter(v_post_id))
     OR (NOT v_is_song AND NOT v_is_chapter AND NOT public.can_view_post(v_post_id)) THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'not_visible');
  END IF;

  -- The profile owner is resolved through the existing profile/auth identity helper.
  IF v_owner IS NOT NULL AND public.is_banterlore_owner(v_owner::text) THEN
    IF v_is_chapter THEN
      SELECT COUNT(*)::bigint INTO v_new_views FROM public.post_views WHERE post_id::text = v_post_id;
    ELSIF v_is_song THEN
      SELECT GREATEST(COALESCE(ps.plays_count, 0), COALESCE(ps.view_count, 0))::bigint
      INTO v_new_views
      FROM public.posted_songs ps
      WHERE ps.id::text = v_post_id;
    ELSE
      SELECT COALESCE(up.views_count, 0)::bigint
      INTO v_new_views
      FROM public.user_posts up
      WHERE up.id::text = v_post_id;
    END IF;
    RETURN jsonb_build_object('success', true, 'counted', false, 'views_count', COALESCE(v_new_views, 0), 'reason', 'self_view');
  END IF;

  -- Serialize concurrent requests for the same viewer/device and content.
  v_lock_key := pg_catalog.hashtextextended(
    'post:' || v_post_id || ':' || COALESCE(v_viewer::text, v_device),
    0
  );
  PERFORM pg_catalog.pg_advisory_xact_lock(v_lock_key);

  IF v_viewer IS NOT NULL THEN
    IF EXISTS (
      SELECT 1 FROM public.post_views pv
      WHERE pv.post_id::text = v_post_id
        AND pv.viewer_id = v_viewer
        AND pv.created_at > now() - interval '30 minutes'
    ) THEN
      IF v_is_chapter THEN
        SELECT COUNT(*)::bigint INTO v_new_views FROM public.post_views WHERE post_id::text = v_post_id;
      ELSIF v_is_song THEN
        SELECT GREATEST(COALESCE(ps.plays_count, 0), COALESCE(ps.view_count, 0))::bigint
        INTO v_new_views FROM public.posted_songs ps WHERE ps.id::text = v_post_id;
      ELSE
        SELECT COALESCE(up.views_count, 0)::bigint
        INTO v_new_views FROM public.user_posts up WHERE up.id::text = v_post_id;
      END IF;
      RETURN jsonb_build_object('success', true, 'counted', false, 'views_count', COALESCE(v_new_views, 0), 'reason', 'deduplicated');
    END IF;
  ELSE
    IF EXISTS (
      SELECT 1 FROM public.post_views pv
      WHERE pv.post_id::text = v_post_id
        AND pv.viewer_id IS NULL
        AND pv.device_id = v_device
        AND pv.created_at > now() - interval '30 minutes'
    ) THEN
      IF v_is_chapter THEN
        SELECT COUNT(*)::bigint INTO v_new_views FROM public.post_views WHERE post_id::text = v_post_id;
      ELSIF v_is_song THEN
        SELECT GREATEST(COALESCE(ps.plays_count, 0), COALESCE(ps.view_count, 0))::bigint
        INTO v_new_views FROM public.posted_songs ps WHERE ps.id::text = v_post_id;
      ELSE
        SELECT COALESCE(up.views_count, 0)::bigint
        INTO v_new_views FROM public.user_posts up WHERE up.id::text = v_post_id;
      END IF;
      RETURN jsonb_build_object('success', true, 'counted', false, 'views_count', COALESCE(v_new_views, 0), 'reason', 'deduplicated');
    END IF;
  END IF;

  INSERT INTO public.post_views (
    post_id, owner_id, viewer_id, device_id, post_type, is_boosted, boost_id
  )
  VALUES (
    v_post_id::uuid, v_owner, v_viewer, v_device, v_type, false, NULL
  );

  -- The existing AFTER INSERT trigger updates user_posts.views_count.
  -- Songs have their own plays_count and are incremented atomically here.
  IF v_is_chapter THEN
    SELECT COUNT(*)::bigint INTO v_new_views FROM public.post_views WHERE post_id::text = v_post_id;
  ELSIF v_is_song THEN
    UPDATE public.posted_songs ps
    SET plays_count = COALESCE(ps.plays_count, 0) + 1
    WHERE ps.id::text = v_post_id
    RETURNING GREATEST(COALESCE(ps.plays_count, 0), COALESCE(ps.view_count, 0))::bigint
    INTO v_new_views;
  ELSE
    SELECT COALESCE(up.views_count, 0)::bigint
    INTO v_new_views
    FROM public.user_posts up
    WHERE up.id::text = v_post_id;
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'counted', true,
    'views_count', COALESCE(v_new_views, 0)
  );
EXCEPTION WHEN OTHERS THEN
  RAISE WARNING '[record_post_view] failed: % (%)', SQLERRM, SQLSTATE;
  RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'internal_error');
END;
$$;

-- Keep older UUID callers working while routing them through the same recorder.
CREATE OR REPLACE FUNCTION public.record_post_view(
  p_post_id uuid,
  p_viewer_id uuid DEFAULT NULL,
  p_device_id text DEFAULT NULL,
  p_post_type text DEFAULT 'post'
)
RETURNS bigint
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_result jsonb;
BEGIN
  v_result := public.record_post_view(
    p_post_id::text, NULL::uuid, p_device_id, p_post_type, false
  );
  RETURN COALESCE(NULLIF(v_result->>'views_count', '')::bigint, 0);
END;
$$;

-- Batch totals include normal posts, official songs, and story chapters.
CREATE OR REPLACE FUNCTION public.get_posts_view_counts(p_post_ids uuid[])
RETURNS TABLE(post_id uuid, views_count bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $function$
  WITH ids AS (
    SELECT DISTINCT u.pid FROM pg_catalog.unnest(p_post_ids) AS u(pid)
  ),
  pv AS (
    SELECT v.post_id AS pid, COUNT(*)::bigint AS cnt
    FROM public.post_views v
    WHERE v.post_id = ANY(p_post_ids)
    GROUP BY v.post_id
  )
  SELECT
    ids.pid,
    GREATEST(
      COALESCE(up.views_count, 0),
      COALESCE(ps.plays_count, 0),
      COALESCE(ps.view_count, 0),
      COALESCE(pv.cnt, 0)
    )::bigint
  FROM ids
  LEFT JOIN public.user_posts up ON up.id = ids.pid
  LEFT JOIN public.posted_songs ps ON ps.id = ids.pid
  LEFT JOIN pv ON pv.pid = ids.pid
  WHERE public.can_view_post(ids.pid::text)
     OR public.can_view_song(ids.pid::text)
     OR public.can_view_chapter(ids.pid::text);
$function$;

-- Lifetime profile total: sum each content item's authoritative MAX counter once.
CREATE OR REPLACE FUNCTION public.get_user_total_views(_user_id uuid)
RETURNS bigint
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  WITH owner_ids AS (
    SELECT _user_id AS owner_id
    UNION
    SELECT p.id FROM public.profiles p WHERE p.user_id = _user_id
    UNION
    SELECT p.user_id FROM public.profiles p WHERE p.id = _user_id
  ),
  content_ids AS (
    SELECT up.id FROM public.user_posts up
    WHERE up.user_id IN (SELECT owner_id FROM owner_ids)
    UNION
    SELECT ps.id FROM public.posted_songs ps
    WHERE ps.user_id IN (SELECT owner_id FROM owner_ids)
    UNION
    SELECT c.id FROM public.chapters c
    JOIN public.stories st ON st.id = c.story_id
    WHERE st.author_id IN (SELECT owner_id FROM owner_ids)
  )
  SELECT CASE
    WHEN _user_id IS NULL OR NOT public.can_view_profile_content(_user_id::text) THEN 0::bigint
    ELSE COALESCE((
      SELECT SUM(c.views_count)::bigint
      FROM public.get_posts_view_counts(ARRAY(SELECT id FROM content_ids)) c
    ), 0)::bigint
  END;
$$;

-- Creator-only totals; organic views remain the separate 90-day non-boosted metric.
CREATE OR REPLACE FUNCTION public.get_creator_view_counts()
RETURNS TABLE(total_views bigint, organic_views bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  WITH owner_ids AS (
    SELECT auth.uid() AS owner_id
    UNION
    SELECT p.id FROM public.profiles p WHERE p.user_id = auth.uid()
  ),
  organic AS (
    SELECT COUNT(*)::bigint AS organic_count
    FROM public.post_views pv
    WHERE pv.owner_id IN (SELECT owner_id FROM owner_ids)
      AND pv.is_boosted IS FALSE
      AND pv.viewer_id IS NOT NULL
      AND pv.created_at >= now() - interval '90 days'
  )
  SELECT public.get_user_total_views(auth.uid())::bigint,
         COALESCE(organic.organic_count, 0)::bigint
  FROM organic;
$$;

-- Single-content total shared by detail screens and analytics.
CREATE OR REPLACE FUNCTION public.get_post_view_count(p_post_id uuid)
RETURNS bigint
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_count bigint := 0;
BEGIN
  IF p_post_id IS NULL
     OR NOT (public.can_view_post(p_post_id::text) OR public.can_view_song(p_post_id::text) OR public.can_view_chapter(p_post_id::text)) THEN
    RETURN 0;
  END IF;
  SELECT c.views_count INTO v_count
  FROM public.get_posts_view_counts(ARRAY[p_post_id]) c
  LIMIT 1;
  RETURN COALESCE(v_count, 0);
END;
$$;

-- Private history for the signed-in viewer; raw ledger SELECT remains revoked.
CREATE OR REPLACE FUNCTION public.get_my_post_view_history(p_limit integer DEFAULT 200)
RETURNS TABLE(post_id uuid, created_at timestamptz)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT pv.post_id, pv.created_at
  FROM public.post_views pv
  WHERE auth.uid() IS NOT NULL
    AND pv.viewer_id IN (
      SELECT auth.uid()
      UNION
      SELECT p.id FROM public.profiles p WHERE p.user_id = auth.uid()
    )
  ORDER BY pv.created_at DESC
  LIMIT GREATEST(1, LEAST(COALESCE(p_limit, 200), 500));
$$;

-- Owner-only timeline events. No viewer/device/IP identifiers are exposed.
CREATE OR REPLACE FUNCTION public.get_owner_post_view_events(
  p_post_id uuid,
  p_since timestamptz DEFAULT now() - interval '370 days'
)
RETURNS TABLE(created_at timestamptz, is_boosted boolean, boost_id uuid)
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_owner uuid;
BEGIN
  SELECT up.user_id INTO v_owner
  FROM public.user_posts up WHERE up.id = p_post_id LIMIT 1;

  IF v_owner IS NULL THEN
    SELECT ps.user_id INTO v_owner
    FROM public.posted_songs ps WHERE ps.id = p_post_id LIMIT 1;
  END IF;

  IF v_owner IS NULL THEN
    SELECT st.author_id INTO v_owner
    FROM public.chapters c JOIN public.stories st ON st.id = c.story_id
    WHERE c.id = p_post_id LIMIT 1;
  END IF;

  IF v_owner IS NULL
     OR NOT (public.is_banterlore_owner(v_owner::text) OR public.is_platform_admin()) THEN
    RETURN;
  END IF;

  RETURN QUERY
  SELECT pv.created_at, COALESCE(pv.is_boosted, false), pv.boost_id
  FROM public.post_views pv
  WHERE pv.post_id = p_post_id
    AND pv.created_at >= COALESCE(p_since, '-infinity'::timestamptz)
  ORDER BY pv.created_at;
END;
$$;

REVOKE ALL ON FUNCTION public.handle_post_view_content_delete() FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_posts_view_counts(uuid[]) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.record_post_view(text,uuid,text,text,boolean) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.record_post_view(uuid,uuid,text,text) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_user_total_views(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_creator_view_counts() FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_post_view_count(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_my_post_view_history(integer) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_owner_post_view_events(uuid,timestamptz) FROM PUBLIC;

GRANT EXECUTE ON FUNCTION public.get_posts_view_counts(uuid[]) TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.record_post_view(text,uuid,text,text,boolean) TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.record_post_view(uuid,uuid,text,text) TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.get_user_total_views(uuid) TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.get_creator_view_counts() TO authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.get_post_view_count(uuid) TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.get_my_post_view_history(integer) TO authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.get_owner_post_view_events(uuid,timestamptz) TO authenticated, service_role;

NOTIFY pgrst, 'reload schema';
COMMIT;
