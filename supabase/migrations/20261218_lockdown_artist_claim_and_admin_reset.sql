-- ============================================================================
-- BanterLore Artist Claim Security Lockdown & Admin Reset Migration
-- Date: 2026-12-18
--
-- Fixes critical privilege-escalation vulnerabilities found in the Music Claim flow:
--   1. Previously, public.claim_artist_profile() was executable by ANY authenticated
--      user with zero server-side ownership proof and zero duplicate-claim checks,
--      allowing anyone to self-grant `is_verified = true`, a `verified` badge, and
--      another artist's `apple_music_artist_id`.
--   2. Adds a partial UNIQUE index on profiles.apple_music_artist_id so two accounts
--      can NEVER claim the same artist ID.
--   3. Revokes EXECUTE on claim_artist_profile() from PUBLIC, anon, and authenticated.
--      Only trusted backend functions (service_role) may grant artist ownership after
--      real server-side verification.
--   4. Adds admin_reset_artist_claim(p_target_user_id uuid) (admin/service_role only)
--      to completely wipe a fraudulent artist claim, all posted_songs, official music
--      videos, dependent engagement rows, and artist verification badges while keeping
--      the user's main account intact.
-- ============================================================================

-- 1. Ensure columns exist before indexing
DO $$
BEGIN
  IF to_regclass('public.profiles') IS NOT NULL THEN
    ALTER TABLE public.profiles ADD COLUMN IF NOT EXISTS apple_music_artist_id text;
    ALTER TABLE public.profiles ADD COLUMN IF NOT EXISTS youtube_channel_id text;
  END IF;
END
$$;

-- 2. Prevent duplicate artist claims across accounts at the database level
--    (If duplicates already exist in production, resolve them first using the Admin
--    SQL snippet at the bottom of this file, then re-run this index statement.)
CREATE UNIQUE INDEX IF NOT EXISTS idx_profiles_unique_apple_music_artist_id
  ON public.profiles (apple_music_artist_id)
  WHERE NULLIF(trim(COALESCE(apple_music_artist_id, '')), '') IS NOT NULL;

-- 3. Lock down claim_artist_profile() to service_role ONLY + reject duplicates
DROP FUNCTION IF EXISTS public.claim_artist_profile(text, text, text);
CREATE OR REPLACE FUNCTION public.claim_artist_profile(
  p_target_user_id uuid,
  p_artist_id text,
  p_artist_name text DEFAULT NULL,
  p_youtube_channel_id text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_clean_artist_id text := NULLIF(trim(COALESCE(p_artist_id, '')), '');
  v_clean_channel_id text := NULLIF(trim(COALESCE(p_youtube_channel_id, '')), '');
  v_existing_owner uuid;
  v_specs text[];
BEGIN
  -- Strictly block direct client calls: only service_role may execute verified claims
  IF COALESCE(current_setting('request.jwt.claim.role', true), '') <> 'service_role'
     AND current_user NOT IN ('postgres', 'supabase_admin') THEN
    RAISE EXCEPTION 'Server-side ownership verification required' USING ERRCODE = '42501';
  END IF;

  IF p_target_user_id IS NULL THEN
    RAISE EXCEPTION 'Target user ID is required' USING ERRCODE = '22023';
  END IF;

  IF v_clean_artist_id IS NULL THEN
    RAISE EXCEPTION 'Artist ID is required' USING ERRCODE = '22023';
  END IF;

  -- Reject if another account already holds this Apple Music artist ID
  SELECT p.user_id INTO v_existing_owner
  FROM public.profiles p
  WHERE p.apple_music_artist_id = v_clean_artist_id
    AND p.user_id <> p_target_user_id
  LIMIT 1;

  IF v_existing_owner IS NOT NULL THEN
    RAISE EXCEPTION 'This artist profile has already been claimed by another account'
      USING ERRCODE = '23505';
  END IF;

  SELECT COALESCE(p.specializations, ARRAY[]::text[])
  INTO v_specs
  FROM public.profiles p
  WHERE p.user_id = p_target_user_id
  LIMIT 1;

  IF NOT (v_specs @> ARRAY['Verified Artist']) THEN
    v_specs := array_append(v_specs, 'Verified Artist');
  END IF;
  IF NOT (v_specs @> ARRAY['Music Artist']) THEN
    v_specs := array_append(v_specs, 'Music Artist');
  END IF;

  PERFORM set_config('app.bypass_profile_guard', 'on', true);

  UPDATE public.profiles
  SET
    apple_music_artist_id = v_clean_artist_id,
    youtube_channel_id = COALESCE(v_clean_channel_id, youtube_channel_id),
    primary_domain = COALESCE(NULLIF(trim(primary_domain), ''), 'Music Artist'),
    niche = COALESCE(NULLIF(trim(niche), ''), 'Music'),
    specializations = v_specs,
    is_verified = true,
    updated_at = now()
  WHERE user_id = p_target_user_id;

  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id = p_target_user_id) THEN
      UPDATE public.verification_badges
      SET
        badge_type = 'verified',
        meets_criteria = true,
        granted_at = now(),
        notes = COALESCE(NULLIF(trim(COALESCE(p_artist_name, '')), ''), 'Verified Artist')
                || COALESCE(' | Channel: ' || v_clean_channel_id, '')
      WHERE user_id = p_target_user_id;
    ELSE
      INSERT INTO public.verification_badges (user_id, badge_type, granted_by, granted_at, meets_criteria, notes)
      VALUES (
        p_target_user_id,
        'verified',
        p_target_user_id,
        now(),
        true,
        COALESCE(NULLIF(trim(COALESCE(p_artist_name, '')), ''), 'Verified Artist')
        || COALESCE(' | Channel: ' || v_clean_channel_id, '')
      );
    END IF;
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'user_id', p_target_user_id,
    'apple_music_artist_id', v_clean_artist_id,
    'is_verified', true
  );
END;
$$;

REVOKE ALL ON FUNCTION public.claim_artist_profile(uuid, text, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.claim_artist_profile(uuid, text, text, text) TO service_role;

-- 4. Admin-only reset RPC to wipe a fraudulent artist claim & songs completely
DROP FUNCTION IF EXISTS public.admin_reset_artist_claim(uuid);
CREATE OR REPLACE FUNCTION public.admin_reset_artist_claim(
  p_target_user_id uuid
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_caller uuid := auth.uid();
  v_is_admin boolean := false;
  v_pid uuid;
  v_id_set uuid[];
  v_specs text[];
  v_domain text;
  v_niche text;
  v_still_verified boolean := false;
  v_deleted_song_ids uuid[] := ARRAY[]::uuid[];
  v_deleted_song_audio_urls text[] := ARRAY[]::text[];
  v_deleted_video_ids uuid[] := ARRAY[]::uuid[];
  v_all_deleted_ids uuid[] := ARRAY[]::uuid[];
  v_all_deleted_text_ids text[] := ARRAY[]::text[];
  v_songs_deleted integer := 0;
  v_videos_deleted integer := 0;
BEGIN
  IF COALESCE(current_setting('request.jwt.claim.role', true), '') = 'service_role'
     OR current_user IN ('postgres', 'supabase_admin') THEN
    v_is_admin := true;
  ELSIF v_caller IS NOT NULL AND to_regclass('public.user_roles') IS NOT NULL THEN
    SELECT EXISTS (
      SELECT 1 FROM public.user_roles
      WHERE user_id = v_caller AND role::text IN ('admin', 'super_admin')
    ) INTO v_is_admin;
  END IF;

  IF NOT v_is_admin THEN
    RAISE EXCEPTION 'Admin privileges required' USING ERRCODE = '42501';
  END IF;

  IF p_target_user_id IS NULL THEN
    RAISE EXCEPTION 'Target user ID is required' USING ERRCODE = '22023';
  END IF;

  SELECT
    p.id,
    COALESCE(p.specializations, ARRAY[]::text[]),
    p.primary_domain,
    p.niche
  INTO v_pid, v_specs, v_domain, v_niche
  FROM public.profiles p
  WHERE p.user_id = p_target_user_id OR p.id = p_target_user_id
  LIMIT 1;

  v_id_set := CASE
    WHEN v_pid IS NOT NULL AND v_pid <> p_target_user_id THEN ARRAY[p_target_user_id, v_pid]
    ELSE ARRAY[p_target_user_id]
  END;

  -- Strip artist specializations while keeping the main user account intact
  SELECT COALESCE(array_agg(s), ARRAY[]::text[])
  INTO v_specs
  FROM unnest(COALESCE(v_specs, ARRAY[]::text[])) AS s
  WHERE s IS NOT NULL
    AND trim(s) <> ''
    AND s NOT IN ('Verified Artist', 'Music Artist');

  IF array_length(v_specs, 1) IS NULL OR array_length(v_specs, 1) = 0 THEN
    v_specs := ARRAY['Entertainment'];
  END IF;

  IF NULLIF(trim(COALESCE(v_domain, '')), '') IS NULL OR v_domain = 'Music Artist' THEN
    v_domain := 'Entertainment & Media';
  END IF;
  IF NULLIF(trim(COALESCE(v_niche, '')), '') IS NULL THEN
    v_niche := 'Entertainment';
  END IF;

  -- Delete all songs belonging to this user
  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT
      COALESCE(array_agg(ps.id), ARRAY[]::uuid[]),
      COALESCE(array_agg(ps.audio_url) FILTER (WHERE NULLIF(trim(COALESCE(ps.audio_url, '')), '') IS NOT NULL), ARRAY[]::text[])
    INTO v_deleted_song_ids, v_deleted_song_audio_urls
    FROM public.posted_songs ps
    WHERE ps.user_id = ANY(v_id_set);

    DELETE FROM public.posted_songs
    WHERE user_id = ANY(v_id_set);
    GET DIAGNOSTICS v_songs_deleted = ROW_COUNT;
  END IF;

  -- Delete any official music video posts linked to those songs
  IF to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT COALESCE(array_agg(up.id), ARRAY[]::uuid[])
    INTO v_deleted_video_ids
    FROM public.user_posts up
    WHERE up.user_id = ANY(v_id_set)
      AND (
        COALESCE(to_jsonb(up)->>'song_id', '') <> ''
        OR COALESCE(to_jsonb(up)->>'posted_song_id', '') <> ''
        OR COALESCE(to_jsonb(up)->>'source_type', '') ILIKE '%artist%'
        OR COALESCE(to_jsonb(up)->>'post_type', '') = 'artist_video'
        OR COALESCE(to_jsonb(up)->'specialization_tags', '[]'::jsonb) @> '["#official_music_video"]'::jsonb
        OR COALESCE(to_jsonb(up)->'specialization_tags', '[]'::jsonb) @> '["#artist_release"]'::jsonb
        OR (
          array_length(v_deleted_song_audio_urls, 1) IS NOT NULL
          AND COALESCE(to_jsonb(up)->>'audio_url', '') = ANY(v_deleted_song_audio_urls)
        )
      );

    IF array_length(v_deleted_video_ids, 1) IS NOT NULL THEN
      DELETE FROM public.user_posts WHERE id = ANY(v_deleted_video_ids);
      GET DIAGNOSTICS v_videos_deleted = ROW_COUNT;
    END IF;
  END IF;

  v_all_deleted_ids := COALESCE(v_deleted_song_ids, ARRAY[]::uuid[]) || COALESCE(v_deleted_video_ids, ARRAY[]::uuid[]);
  SELECT COALESCE(array_agg(x::text), ARRAY[]::text[]) INTO v_all_deleted_text_ids FROM unnest(v_all_deleted_ids) AS x;

  IF array_length(v_all_deleted_ids, 1) IS NOT NULL THEN
    BEGIN
      IF to_regclass('public.reactions') IS NOT NULL THEN
        DELETE FROM public.reactions WHERE content_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.comments') IS NOT NULL THEN
        DELETE FROM public.comments WHERE media_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.post_views') IS NOT NULL THEN
        DELETE FROM public.post_views WHERE post_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.reposts') IS NOT NULL THEN
        DELETE FROM public.reposts WHERE post_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.post_favorites') IS NOT NULL THEN
        DELETE FROM public.post_favorites WHERE post_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.song_unlocks') IS NOT NULL AND array_length(v_deleted_song_ids, 1) IS NOT NULL THEN
        DELETE FROM public.song_unlocks WHERE song_id = ANY(v_deleted_song_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.notifications') IS NOT NULL THEN
        DELETE FROM public.notifications
        WHERE event_id = ANY(v_all_deleted_text_ids)
           OR (to_jsonb(notifications)->>'post_id') = ANY(v_all_deleted_text_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
    BEGIN
      IF to_regclass('public.sounds') IS NOT NULL AND array_length(v_deleted_song_audio_urls, 1) IS NOT NULL THEN
        DELETE FROM public.sounds WHERE audio_url = ANY(v_deleted_song_audio_urls);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;
  END IF;

  -- Clear pinned artist content
  BEGIN
    UPDATE public.profiles
    SET pinned_content_id = NULL, pinned_content_type = NULL
    WHERE user_id = ANY(v_id_set)
      AND (pinned_content_type = 'song' OR pinned_content_id::text = ANY(v_all_deleted_text_ids));
  EXCEPTION WHEN OTHERS THEN NULL; END;

  -- Remove artist & self-granted verification badges
  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    DELETE FROM public.verification_badges vb
    WHERE vb.user_id = ANY(v_id_set)
      AND (
        COALESCE(to_jsonb(vb)->>'notes', '') ILIKE '%Verified Artist%'
        OR COALESCE(to_jsonb(vb)->>'notes', '') ILIKE '%Channel:%'
        OR COALESCE(vb.badge_type, '') IN ('artist', 'verified_artist', 'verified')
      );

    SELECT EXISTS (
      SELECT 1 FROM public.verification_badges vb
      WHERE vb.user_id = ANY(v_id_set) AND COALESCE(vb.meets_criteria, true) = true
    ) INTO v_still_verified;
  END IF;

  -- Reset artist profile columns so the user must legitimately re-claim
  PERFORM set_config('app.bypass_profile_guard', 'on', true);

  UPDATE public.profiles
  SET
    apple_music_artist_id = NULL,
    youtube_channel_id = NULL,
    primary_domain = v_domain,
    niche = v_niche,
    specializations = v_specs,
    is_verified = v_still_verified,
    updated_at = now()
  WHERE user_id = ANY(v_id_set) OR id = ANY(v_id_set);

  RETURN jsonb_build_object(
    'success', true,
    'target_user_id', p_target_user_id,
    'is_verified', v_still_verified,
    'songs_deleted', v_songs_deleted,
    'videos_deleted', v_videos_deleted
  );
END;
$$;

REVOKE ALL ON FUNCTION public.admin_reset_artist_claim(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.admin_reset_artist_claim(uuid) TO authenticated, service_role;

-- ============================================================================
-- READY-TO-RUN ADMIN SQL SNIPPET (Run manually in Supabase SQL Editor)
-- Replace 'OFFENDING_USERNAME_HERE' with the user's @username (without @)
-- or pass their user_id UUID directly to admin_reset_artist_claim().
-- ============================================================================
--
-- -- Step A: Inspect the user and all songs/artist claims first
-- SELECT user_id, username, display_name, is_verified, apple_music_artist_id, youtube_channel_id
-- FROM public.profiles
-- WHERE lower(username) = lower('OFFENDING_USERNAME_HERE');
--
-- -- Step B: Wipe their artist profile, verification badge, and all posted songs
-- SELECT public.admin_reset_artist_claim(
--   (SELECT user_id FROM public.profiles WHERE lower(username) = lower('OFFENDING_USERNAME_HERE') LIMIT 1)
-- );
--
-- -- Step C: Optional — check if any other duplicate artist IDs exist
-- SELECT apple_music_artist_id, count(*), array_agg(username) AS usernames
-- FROM public.profiles
-- WHERE NULLIF(trim(COALESCE(apple_music_artist_id, '')), '') IS NOT NULL
-- GROUP BY apple_music_artist_id
-- HAVING count(*) > 1;
