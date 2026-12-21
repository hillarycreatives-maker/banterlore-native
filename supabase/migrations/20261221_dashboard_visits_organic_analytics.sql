-- ============================================================================
-- BANTERLORE: HARDENED DASHBOARD ANALYTICS, VISITS & ORGANIC VS BOOSTED SYNC
-- Combines strict RLS/RPC security, backward-compatible RPC signatures,
-- watch-time & view deduplication, and full BanterLore Dashboard support.
-- Safe & idempotent — run directly in Supabase SQL Editor.
-- Date: 2026-12-21
-- ============================================================================

BEGIN;

-- 1. PROFILE VIEWS (Account Visits — RPC-only writes, owner/admin read)
CREATE TABLE IF NOT EXISTS public.profile_views (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  profile_user_id uuid NOT NULL,
  viewer_id uuid,
  device_id text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_profile_views_owner_date
  ON public.profile_views(profile_user_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_profile_views_viewer_date
  ON public.profile_views(viewer_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_profile_views_device_date
  ON public.profile_views(profile_user_id, device_id, created_at DESC)
  WHERE viewer_id IS NULL;

ALTER TABLE public.profile_views ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "profile_views_select_owner" ON public.profile_views;
DROP POLICY IF EXISTS profile_views_owner_read ON public.profile_views;
CREATE POLICY profile_views_owner_read
  ON public.profile_views
  FOR SELECT
  TO authenticated
  USING (
    profile_user_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.profiles p
      WHERE (p.id = profile_views.profile_user_id OR p.user_id = profile_views.profile_user_id)
        AND p.user_id = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.user_roles ur
      WHERE ur.user_id = auth.uid() AND ur.role::text IN ('admin', 'super_admin')
    )
  );

DROP POLICY IF EXISTS "profile_views_insert_all" ON public.profile_views;
DROP POLICY IF EXISTS profile_views_insert_all ON public.profile_views;
REVOKE ALL ON TABLE public.profile_views FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.profile_views TO authenticated, service_role;

-- 2. SECURE PROFILE VIEW RECORDING
-- Keeps optional p_viewer_id parameter (ignored; server derives auth.uid()) so
-- both 2-arg and legacy 3-arg PostgREST callers work with zero overload ambiguity.
DROP FUNCTION IF EXISTS public.record_profile_view(uuid, uuid, text);
DROP FUNCTION IF EXISTS public.record_profile_view(uuid, text);
DROP FUNCTION IF EXISTS public.record_profile_view(uuid, text, uuid);

CREATE OR REPLACE FUNCTION public.record_profile_view(
  p_profile_user_id uuid,
  p_device_id text DEFAULT NULL,
  p_viewer_id uuid DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_viewer uuid := auth.uid();
  v_owner uuid;
  v_device text;
  v_lock_key bigint;
BEGIN
  IF p_profile_user_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'invalid_profile');
  END IF;

  v_device := NULLIF(trim(COALESCE(p_device_id, '')), '');
  IF v_device IS NOT NULL AND length(v_device) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'invalid_device');
  END IF;

  SELECT p.user_id INTO v_owner
  FROM public.profiles p
  WHERE p.id = p_profile_user_id OR p.user_id = p_profile_user_id
  LIMIT 1;

  IF v_owner IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'profile_not_found');
  END IF;

  IF v_viewer IS NOT NULL AND v_viewer = v_owner THEN
    RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'self_visit');
  END IF;

  IF v_viewer IS NULL AND v_device IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'identity_required');
  END IF;

  v_lock_key := hashtextextended('profile:' || v_owner::text || ':' || COALESCE(v_viewer::text, v_device), 0);
  PERFORM pg_advisory_xact_lock(v_lock_key);

  IF v_viewer IS NOT NULL THEN
    IF EXISTS (
      SELECT 1 FROM public.profile_views pv
      WHERE pv.profile_user_id = v_owner
        AND pv.viewer_id = v_viewer
        AND pv.created_at > now() - interval '30 minutes'
    ) THEN
      RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'deduplicated');
    END IF;
  ELSE
    IF EXISTS (
      SELECT 1 FROM public.profile_views pv
      WHERE pv.profile_user_id = v_owner
        AND pv.viewer_id IS NULL
        AND pv.device_id = v_device
        AND pv.created_at > now() - interval '30 minutes'
    ) THEN
      RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'deduplicated');
    END IF;
  END IF;

  INSERT INTO public.profile_views (profile_user_id, viewer_id, device_id)
  VALUES (v_owner, v_viewer, v_device);

  RETURN jsonb_build_object('success', true, 'counted', true);
EXCEPTION WHEN OTHERS THEN
  RAISE WARNING '[record_profile_view] failed: % (%)', SQLERRM, SQLSTATE;
  RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'internal_error');
END;
$$;

REVOKE ALL ON FUNCTION public.record_profile_view(uuid, text, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.record_profile_view(uuid, text, uuid) TO anon, authenticated, service_role;

-- 3. VIDEO VIEW EVENTS (RPC-only writes, owner/admin read, Organic vs Boosted watch hours)
CREATE TABLE IF NOT EXISTS public.video_view_events (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  viewer_id uuid,
  owner_id uuid,
  device_id text,
  content_type text NOT NULL DEFAULT 'post',
  content_id text NOT NULL,
  watch_seconds numeric NOT NULL DEFAULT 0,
  is_boosted boolean NOT NULL DEFAULT false,
  boost_id uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.video_view_events
  ADD COLUMN IF NOT EXISTS owner_id uuid,
  ADD COLUMN IF NOT EXISTS device_id text,
  ADD COLUMN IF NOT EXISTS is_boosted boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS boost_id uuid;

CREATE INDEX IF NOT EXISTS idx_video_events_owner_date
  ON public.video_view_events(owner_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_video_events_content_date
  ON public.video_view_events(content_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_video_events_dedup_viewer
  ON public.video_view_events(content_id, viewer_id, created_at DESC)
  WHERE viewer_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_video_events_dedup_device
  ON public.video_view_events(content_id, device_id, created_at DESC)
  WHERE viewer_id IS NULL AND device_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_video_events_boost
  ON public.video_view_events(is_boosted, created_at DESC);

ALTER TABLE public.video_view_events ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "video_view_events_select_owner" ON public.video_view_events;
DROP POLICY IF EXISTS video_events_owner_read ON public.video_view_events;
CREATE POLICY video_events_owner_read
  ON public.video_view_events
  FOR SELECT
  TO authenticated
  USING (
    owner_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.profiles p
      WHERE (p.id = video_view_events.owner_id OR p.user_id = video_view_events.owner_id)
        AND p.user_id = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.user_roles ur
      WHERE ur.user_id = auth.uid() AND ur.role::text IN ('admin', 'super_admin')
    )
  );

DROP POLICY IF EXISTS "video_view_events_insert_all" ON public.video_view_events;
DROP POLICY IF EXISTS video_view_events_insert_all ON public.video_view_events;
REVOKE ALL ON TABLE public.video_view_events FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.video_view_events TO authenticated, service_role;

-- 4. SECURE VIDEO EVENT RECORDING
-- Never trusts client p_is_boosted; validates boost strictly from post_boosts.
-- Enforces per-event cap (1800s = 30m), 60s cooldown, and 1800s/hour cap per viewer/device + content.
DROP FUNCTION IF EXISTS public.record_video_view(text, text, numeric, text);
DROP FUNCTION IF EXISTS public.record_video_view(text, text, numeric, text, boolean);

CREATE OR REPLACE FUNCTION public.record_video_view(
  p_content_id text,
  p_content_type text DEFAULT 'post',
  p_watch_seconds numeric DEFAULT 0,
  p_device_id text DEFAULT NULL,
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
  v_canonical_owner uuid;
  v_device text;
  v_content text;
  v_type text;
  v_watch numeric;
  v_recent_watch numeric := 0;
  v_lock_key bigint;
  v_boost_id uuid := NULL;
  v_boosted boolean := false;
BEGIN
  v_content := NULLIF(trim(COALESCE(p_content_id, '')), '');
  IF v_content IS NULL OR length(v_content) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'invalid_content');
  END IF;

  v_device := NULLIF(trim(COALESCE(p_device_id, '')), '');
  IF v_device IS NOT NULL AND length(v_device) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'invalid_device');
  END IF;

  IF v_viewer IS NULL AND v_device IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'identity_required');
  END IF;

  v_watch := GREATEST(0, LEAST(COALESCE(p_watch_seconds, 0), 1800));
  IF v_watch <= 0 THEN
    RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'zero_watch');
  END IF;

  v_type := COALESCE(NULLIF(trim(COALESCE(p_content_type, '')), ''), 'post');

  IF v_type = 'song' AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT user_id INTO v_owner
    FROM public.posted_songs
    WHERE id::text = v_content
    LIMIT 1;
  END IF;

  IF v_owner IS NULL AND to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT user_id INTO v_owner
    FROM public.user_posts
    WHERE id::text = v_content
    LIMIT 1;
  END IF;

  IF v_owner IS NULL AND v_type <> 'song' AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT user_id INTO v_owner
    FROM public.posted_songs
    WHERE id::text = v_content
    LIMIT 1;
  END IF;

  IF v_owner IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'content_not_found');
  END IF;

  -- Resolve canonical auth owner ID if user_posts.user_id stored profiles.id
  SELECT p.user_id INTO v_canonical_owner
  FROM public.profiles p
  WHERE p.id = v_owner OR p.user_id = v_owner
  LIMIT 1;
  IF v_canonical_owner IS NOT NULL THEN
    v_owner := v_canonical_owner;
  END IF;

  -- Ignore creator's own watch time from monetization watch hours
  IF v_viewer IS NOT NULL AND v_viewer = v_owner THEN
    RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'self_watch');
  END IF;

  v_lock_key := hashtextextended('video:' || v_content || ':' || COALESCE(v_viewer::text, v_device), 0);
  PERFORM pg_advisory_xact_lock(v_lock_key);

  IF v_viewer IS NOT NULL THEN
    IF EXISTS (
      SELECT 1 FROM public.video_view_events vv
      WHERE vv.content_id = v_content
        AND vv.viewer_id = v_viewer
        AND vv.created_at > now() - interval '60 seconds'
    ) THEN
      RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'deduplicated');
    END IF;

    SELECT COALESCE(SUM(vv.watch_seconds), 0) INTO v_recent_watch
    FROM public.video_view_events vv
    WHERE vv.content_id = v_content
      AND vv.viewer_id = v_viewer
      AND vv.created_at > now() - interval '1 hour';
  ELSE
    IF EXISTS (
      SELECT 1 FROM public.video_view_events vv
      WHERE vv.content_id = v_content
        AND vv.viewer_id IS NULL
        AND vv.device_id = v_device
        AND vv.created_at > now() - interval '60 seconds'
    ) THEN
      RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'deduplicated');
    END IF;

    SELECT COALESCE(SUM(vv.watch_seconds), 0) INTO v_recent_watch
    FROM public.video_view_events vv
    WHERE vv.content_id = v_content
      AND vv.viewer_id IS NULL
      AND vv.device_id = v_device
      AND vv.created_at > now() - interval '1 hour';
  END IF;

  v_watch := LEAST(v_watch, GREATEST(0, 1800 - v_recent_watch));
  IF v_watch <= 0 THEN
    RETURN jsonb_build_object('success', true, 'counted', false, 'reason', 'hourly_cap_reached');
  END IF;

  -- Strictly derive boost attribution from active verified campaigns only
  IF to_regclass('public.post_boosts') IS NOT NULL THEN
    SELECT pb.id INTO v_boost_id
    FROM public.post_boosts pb
    WHERE pb.post_id::text = v_content
      AND pb.status = 'active'
      AND pb.created_at <= now()
      AND (pb.completed_at IS NULL OR now() <= pb.completed_at)
    ORDER BY pb.created_at DESC
    LIMIT 1;
    IF v_boost_id IS NOT NULL THEN
      v_boosted := true;
    END IF;
  END IF;

  INSERT INTO public.video_view_events (
    viewer_id, owner_id, device_id, content_type, content_id, watch_seconds, is_boosted, boost_id
  )
  VALUES (
    v_viewer, v_owner, v_device, v_type, v_content, v_watch, v_boosted, v_boost_id
  );

  RETURN jsonb_build_object(
    'success', true,
    'counted', true,
    'watch_seconds', v_watch,
    'is_boosted', v_boosted
  );
EXCEPTION WHEN OTHERS THEN
  RAISE WARNING '[record_video_view] failed: % (%)', SQLERRM, SQLSTATE;
  RETURN jsonb_build_object('success', false, 'counted', false, 'reason', 'internal_error');
END;
$$;

REVOKE ALL ON FUNCTION public.record_video_view(text, text, numeric, text, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.record_video_view(text, text, numeric, text, boolean) TO anon, authenticated, service_role;

-- 5. POST VIEWS HARDENING, HISTORICAL BACKFILL & SERVER-VERIFIED BOOST TAGGING
DO $$
BEGIN
  IF to_regclass('public.post_views') IS NOT NULL THEN
    ALTER TABLE public.post_views
      ADD COLUMN IF NOT EXISTS viewer_id uuid,
      ADD COLUMN IF NOT EXISTS device_id text,
      ADD COLUMN IF NOT EXISTS post_type text DEFAULT 'post',
      ADD COLUMN IF NOT EXISTS owner_id uuid,
      ADD COLUMN IF NOT EXISTS is_boosted boolean NOT NULL DEFAULT false,
      ADD COLUMN IF NOT EXISTS boost_id uuid;

    CREATE INDEX IF NOT EXISTS idx_post_views_owner_date
      ON public.post_views(owner_id, created_at DESC);
    CREATE INDEX IF NOT EXISTS idx_post_views_boost
      ON public.post_views(is_boosted, created_at DESC);
    CREATE INDEX IF NOT EXISTS idx_post_views_dedup_viewer
      ON public.post_views(post_id, viewer_id, created_at DESC)
      WHERE viewer_id IS NOT NULL;
    CREATE INDEX IF NOT EXISTS idx_post_views_dedup_device
      ON public.post_views(post_id, device_id, created_at DESC)
      WHERE viewer_id IS NULL AND device_id IS NOT NULL;

    DROP POLICY IF EXISTS "post_views_insert_all" ON public.post_views;
    DROP POLICY IF EXISTS post_views_insert_all ON public.post_views;
    REVOKE INSERT, UPDATE, DELETE ON TABLE public.post_views FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.post_views TO anon, authenticated, service_role;
  END IF;
END $$;

-- Backfill owner_id AND deterministic overlapping boost attribution for BOTH post_views & video_view_events
DO $$
BEGIN
  IF to_regclass('public.post_views') IS NOT NULL AND to_regclass('public.user_posts') IS NOT NULL THEN
    UPDATE public.post_views pv
    SET owner_id = up.user_id
    FROM public.user_posts up
    WHERE pv.owner_id IS NULL
      AND pv.post_id::text = up.id::text;
  END IF;

  IF to_regclass('public.post_views') IS NOT NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
    UPDATE public.post_views pv
    SET owner_id = ps.user_id
    FROM public.posted_songs ps
    WHERE pv.owner_id IS NULL
      AND pv.post_id::text = ps.id::text;
  END IF;

  IF to_regclass('public.video_view_events') IS NOT NULL AND to_regclass('public.user_posts') IS NOT NULL THEN
    UPDATE public.video_view_events vv
    SET owner_id = up.user_id
    FROM public.user_posts up
    WHERE vv.owner_id IS NULL
      AND vv.content_id::text = up.id::text;
  END IF;

  IF to_regclass('public.video_view_events') IS NOT NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
    UPDATE public.video_view_events vv
    SET owner_id = ps.user_id
    FROM public.posted_songs ps
    WHERE vv.owner_id IS NULL
      AND vv.content_id::text = ps.id::text;
  END IF;

  IF to_regclass('public.post_views') IS NOT NULL AND to_regclass('public.post_boosts') IS NOT NULL THEN
    UPDATE public.post_views pv
    SET is_boosted = true,
        boost_id = (
          SELECT pb.id
          FROM public.post_boosts pb
          WHERE pb.post_id::text = pv.post_id::text
            AND pv.created_at >= pb.created_at
            AND pv.created_at <= COALESCE(pb.completed_at, now())
          ORDER BY pb.created_at DESC
          LIMIT 1
        )
    WHERE pv.boost_id IS NULL
      AND EXISTS (
        SELECT 1
        FROM public.post_boosts pb
        WHERE pb.post_id::text = pv.post_id::text
          AND pv.created_at >= pb.created_at
          AND pv.created_at <= COALESCE(pb.completed_at, now())
      );
  END IF;

  IF to_regclass('public.video_view_events') IS NOT NULL AND to_regclass('public.post_boosts') IS NOT NULL THEN
    UPDATE public.video_view_events vv
    SET is_boosted = true,
        boost_id = (
          SELECT pb.id
          FROM public.post_boosts pb
          WHERE pb.post_id::text = vv.content_id::text
            AND vv.created_at >= pb.created_at
            AND vv.created_at <= COALESCE(pb.completed_at, now())
          ORDER BY pb.created_at DESC
          LIMIT 1
        )
    WHERE vv.boost_id IS NULL
      AND EXISTS (
        SELECT 1
        FROM public.post_boosts pb
        WHERE pb.post_id::text = vv.content_id::text
          AND vv.created_at >= pb.created_at
          AND vv.created_at <= COALESCE(pb.completed_at, now())
      );
  END IF;
END $$;

CREATE OR REPLACE FUNCTION public.handle_post_view_owner_and_boost()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_owner uuid;
  v_boost_id uuid;
BEGIN
  IF NEW.owner_id IS NULL AND NEW.post_id IS NOT NULL THEN
    IF to_regclass('public.user_posts') IS NOT NULL THEN
      SELECT up.user_id INTO v_owner
      FROM public.user_posts up
      WHERE up.id::text = NEW.post_id::text
      LIMIT 1;
    END IF;

    IF v_owner IS NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
      SELECT ps.user_id INTO v_owner
      FROM public.posted_songs ps
      WHERE ps.id::text = NEW.post_id::text
      LIMIT 1;
    END IF;

    NEW.owner_id := v_owner;
  END IF;

  IF NEW.post_id IS NOT NULL AND to_regclass('public.post_boosts') IS NOT NULL THEN
    SELECT pb.id INTO v_boost_id
    FROM public.post_boosts pb
    WHERE pb.post_id::text = NEW.post_id::text
      AND pb.status = 'active'
      AND pb.created_at <= now()
      AND (pb.completed_at IS NULL OR now() <= pb.completed_at)
    ORDER BY pb.created_at DESC
    LIMIT 1;
    NEW.boost_id := v_boost_id;
    NEW.is_boosted := (v_boost_id IS NOT NULL);
  ELSE
    NEW.boost_id := NULL;
    NEW.is_boosted := false;
  END IF;

  RETURN NEW;
END;
$$;

DO $$
BEGIN
  IF to_regclass('public.post_views') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_post_views_owner_and_boost ON public.post_views;
    CREATE TRIGGER trg_post_views_owner_and_boost
      BEFORE INSERT ON public.post_views
      FOR EACH ROW
      EXECUTE FUNCTION public.handle_post_view_owner_and_boost();
  END IF;
END $$;

-- 6. SECURE POST VIEW RECORDING
-- Preserves 4-arg & 5-arg caller compatibility while enforcing existence check,
-- self-view exclusion, 30-min deduplication, and server-verified boost lookup.
DROP FUNCTION IF EXISTS public.record_post_view(text, uuid, text, text);
DROP FUNCTION IF EXISTS public.record_post_view(text, uuid, text, text, boolean);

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
  v_lock_key bigint;
  v_new_views integer := 0;
  v_boost_id uuid := NULL;
  v_boosted boolean := false;
BEGIN
  v_post_id := NULLIF(trim(COALESCE(p_post_id, '')), '');
  IF v_post_id IS NULL OR length(v_post_id) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'invalid_post');
  END IF;

  v_device := NULLIF(trim(COALESCE(p_device_id, '')), '');
  IF v_device IS NOT NULL AND length(v_device) > 200 THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'invalid_device');
  END IF;

  IF v_viewer IS NULL AND v_device IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'identity_required');
  END IF;

  v_type := COALESCE(NULLIF(trim(COALESCE(p_post_type, '')), ''), 'post');

  IF v_type = 'song' AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT user_id INTO v_owner
    FROM public.posted_songs
    WHERE id::text = v_post_id
    LIMIT 1;
  END IF;

  IF v_owner IS NULL AND to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT user_id, COALESCE(views_count, 0) INTO v_owner, v_new_views
    FROM public.user_posts
    WHERE id::text = v_post_id
    LIMIT 1;
  END IF;

  IF v_owner IS NULL AND v_type <> 'song' AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT user_id INTO v_owner
    FROM public.posted_songs
    WHERE id::text = v_post_id
    LIMIT 1;
  END IF;

  IF v_owner IS NULL THEN
    RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'post_not_found');
  END IF;

  -- Ignore creator's own post views
  IF v_viewer IS NOT NULL AND (
    v_viewer = v_owner
    OR EXISTS (
      SELECT 1 FROM public.profiles p
      WHERE (p.id = v_owner OR p.user_id = v_owner) AND p.user_id = v_viewer
    )
  ) THEN
    RETURN jsonb_build_object('success', true, 'counted', false, 'views_count', COALESCE(v_new_views, 0), 'reason', 'self_view');
  END IF;

  v_lock_key := hashtextextended('post:' || v_post_id || ':' || COALESCE(v_viewer::text, v_device), 0);
  PERFORM pg_advisory_xact_lock(v_lock_key);

  IF to_regclass('public.post_views') IS NOT NULL THEN
    IF v_viewer IS NOT NULL THEN
      IF EXISTS (
        SELECT 1 FROM public.post_views pv
        WHERE pv.post_id::text = v_post_id
          AND pv.viewer_id = v_viewer
          AND pv.created_at > now() - interval '30 minutes'
      ) THEN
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
        RETURN jsonb_build_object('success', true, 'counted', false, 'views_count', COALESCE(v_new_views, 0), 'reason', 'deduplicated');
      END IF;
    END IF;
  END IF;

  -- Strictly derive boost attribution from active verified campaigns only
  IF to_regclass('public.post_boosts') IS NOT NULL THEN
    SELECT pb.id INTO v_boost_id
    FROM public.post_boosts pb
    WHERE pb.post_id::text = v_post_id
      AND pb.status = 'active'
      AND pb.created_at <= now()
      AND (pb.completed_at IS NULL OR now() <= pb.completed_at)
    ORDER BY pb.created_at DESC
    LIMIT 1;
    IF v_boost_id IS NOT NULL THEN
      v_boosted := true;
    END IF;
  END IF;

  IF to_regclass('public.post_views') IS NOT NULL THEN
    INSERT INTO public.post_views (post_id, owner_id, viewer_id, device_id, post_type, is_boosted, boost_id)
    VALUES (v_post_id, v_owner, v_viewer, v_device, v_type, v_boosted, v_boost_id);
  END IF;

  IF to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT COALESCE(views_count, 0) INTO v_new_views
    FROM public.user_posts
    WHERE id::text = v_post_id;
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'counted', true,
    'views_count', COALESCE(v_new_views, 0),
    'is_boosted', v_boosted
  );
EXCEPTION WHEN OTHERS THEN
  RAISE WARNING '[record_post_view] failed: % (%)', SQLERRM, SQLSTATE;
  RETURN jsonb_build_object('success', false, 'counted', false, 'views_count', 0, 'reason', 'internal_error');
END;
$$;

REVOKE ALL ON FUNCTION public.record_post_view(text, uuid, text, text, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.record_post_view(text, uuid, text, text, boolean) TO anon, authenticated, service_role;

-- 7. OWNER ACCESS TO DELETED POSTS/SONGS IN ANALYTICS
DO $$
BEGIN
  IF to_regclass('public.user_posts') IS NOT NULL THEN
    DROP POLICY IF EXISTS "user_posts_select_own_all_statuses" ON public.user_posts;
    CREATE POLICY "user_posts_select_own_all_statuses"
      ON public.user_posts
      FOR SELECT
      TO authenticated
      USING (
        user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.id = user_posts.user_id AND p.user_id = auth.uid()
        )
      );
  END IF;

  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    DROP POLICY IF EXISTS "posted_songs_select_own_all_statuses" ON public.posted_songs;
    CREATE POLICY "posted_songs_select_own_all_statuses"
      ON public.posted_songs
      FOR SELECT
      TO authenticated
      USING (
        user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.id = posted_songs.user_id AND p.user_id = auth.uid()
        )
      );
  END IF;
END $$;

-- 8. MONETIZATION CRITERIA
DO $$
BEGIN
  IF to_regclass('public.monetization_criteria') IS NOT NULL THEN
    ALTER TABLE public.monetization_criteria
      ADD COLUMN IF NOT EXISTS min_views integer NOT NULL DEFAULT 5000,
      ADD COLUMN IF NOT EXISTS min_watch_hours integer NOT NULL DEFAULT 100,
      ADD COLUMN IF NOT EXISTS min_followers integer NOT NULL DEFAULT 1000,
      ADD COLUMN IF NOT EXISTS min_subscribers integer NOT NULL DEFAULT 10;

    GRANT SELECT ON TABLE public.monetization_criteria TO anon, authenticated, service_role;
  END IF;
END $$;

-- 9. REALTIME PUBLICATION
DO $$
DECLARE
  v_table text;
BEGIN
  FOREACH v_table IN ARRAY ARRAY[
    'profile_views',
    'post_views',
    'video_view_events',
    'reactions',
    'comments',
    'follows',
    'subscriptions',
    'gift_transactions',
    'coin_transactions',
    'song_unlocks',
    'post_boosts',
    'user_notifications'
  ]
  LOOP
    IF to_regclass('public.' || v_table) IS NOT NULL THEN
      BEGIN
        EXECUTE format('ALTER PUBLICATION supabase_realtime ADD TABLE public.%I', v_table);
      EXCEPTION
        WHEN duplicate_object THEN NULL;
        WHEN OTHERS THEN NULL;
      END;
    END IF;
  END LOOP;
END $$;

NOTIFY pgrst, 'reload schema';

COMMIT;
