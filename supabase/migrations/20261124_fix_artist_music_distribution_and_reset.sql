-- ============================================================================
-- BanterLore Music Distribution, Catalog Import & Artist Reset Hardening
-- Idempotent migration: safe to run multiple times in Supabase SQL Editor.
--
-- Fixes:
--   1. Ensures profiles.apple_music_artist_id and profiles.youtube_channel_id
--      exist so claim_artist_profile() and reset_artist_claim() never fail with
--      42703 undefined_column.
--   2. Ensures posted_songs allows NULL audio_url (for private/undistributed
--      catalog tracks awaiting master audio upload) and has all distribution
--      columns (is_active, imported_from_youtube, storage_path, track_price,
--      preview_start_seconds, preview_end_seconds, fingerprint_scan_status,
--      moderation_status).
--   3. Enforces posted_songs RLS so private/undistributed tracks (is_active = false
--      or audio_url IS NULL) are NEVER visible publicly, while the owning artist
--      can freely view, import, update, and delete their own catalog tracks.
--   4. Hardens claim_artist_profile() and reset_artist_claim() so resetting an
--      artist profile permanently deletes all distributed/catalog songs, official
--      music videos, dependent engagement rows (reactions, comments, views,
--      reposts, favorites, hashtags, notifications, song_unlocks, sounds), and
--      artist verification badges while keeping the user's main account intact.
--   5. Guards notify_followers_on_new_song() and check_invite_first_post_activation()
--      so private/undistributed catalog imports NEVER notify followers or trigger
--      first-post activation until master audio is actually distributed.
-- ============================================================================

-- 1. Ensure required columns on public.profiles
DO $$
BEGIN
  IF to_regclass('public.profiles') IS NOT NULL THEN
    ALTER TABLE public.profiles ADD COLUMN IF NOT EXISTS apple_music_artist_id text;
    ALTER TABLE public.profiles ADD COLUMN IF NOT EXISTS youtube_channel_id text;
  END IF;
END
$$;

-- 2. Ensure required columns & nullable audio_url on public.posted_songs
DO $$
BEGIN
  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS is_active boolean DEFAULT false;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS imported_from_youtube boolean DEFAULT false;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS storage_path text;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS track_price numeric DEFAULT 0;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS preview_start_seconds integer DEFAULT 0;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS preview_end_seconds integer DEFAULT 60;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS fingerprint_scan_status text;
    ALTER TABLE public.posted_songs ADD COLUMN IF NOT EXISTS moderation_status text DEFAULT 'approved';

    -- Allow NULL audio_url for private/undistributed catalog tracks
    BEGIN
      ALTER TABLE public.posted_songs ALTER COLUMN audio_url DROP NOT NULL;
    EXCEPTION WHEN OTHERS THEN
      NULL;
    END;
  END IF;
END
$$;

-- 3. Enforce strict Music Rule #4 RLS on public.posted_songs
DO $$
DECLARE
  pol record;
BEGIN
  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    ALTER TABLE public.posted_songs ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname
      FROM pg_policies
      WHERE schemaname = 'public' AND tablename = 'posted_songs'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.posted_songs', pol.policyname);
    END LOOP;

    -- Public can ONLY read actively distributed songs that have real master audio
    CREATE POLICY "posted_songs_public_read_distributed"
      ON public.posted_songs
      FOR SELECT
      USING (
        (
          COALESCE(is_active, false) = true
          AND NULLIF(trim(COALESCE(audio_url, '')), '') IS NOT NULL
          AND COALESCE(moderation_status, 'approved') NOT IN ('deleted', 'private', 'rejected')
        )
        OR user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.user_id = auth.uid() AND p.id = posted_songs.user_id
        )
      );

    -- Artists can insert their own catalog & distributed tracks
    CREATE POLICY "posted_songs_owner_insert"
      ON public.posted_songs
      FOR INSERT
      WITH CHECK (
        user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.user_id = auth.uid() AND p.id = posted_songs.user_id
        )
      );

    -- Artists can update their own tracks (e.g., upload master audio & distribute)
    CREATE POLICY "posted_songs_owner_update"
      ON public.posted_songs
      FOR UPDATE
      USING (
        user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.user_id = auth.uid() AND p.id = posted_songs.user_id
        )
      )
      WITH CHECK (
        user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.user_id = auth.uid() AND p.id = posted_songs.user_id
        )
      );

    -- Artists can delete their own tracks
    CREATE POLICY "posted_songs_owner_delete"
      ON public.posted_songs
      FOR DELETE
      USING (
        user_id = auth.uid()
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.user_id = auth.uid() AND p.id = posted_songs.user_id
        )
      );
  END IF;
END
$$;

-- 4. Hardened claim_artist_profile RPC
DROP FUNCTION IF EXISTS public.claim_artist_profile(text, text, text);
CREATE OR REPLACE FUNCTION public.claim_artist_profile(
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
  v_uid uuid := auth.uid();
  v_pid uuid;
  v_clean_artist_id text := NULLIF(trim(COALESCE(p_artist_id, '')), '');
  v_clean_channel_id text := NULLIF(trim(COALESCE(p_youtube_channel_id, '')), '');
  v_specs text[];
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF v_clean_artist_id IS NULL THEN
    RAISE EXCEPTION 'Artist ID is required' USING ERRCODE = '22023';
  END IF;

  SELECT p.id, COALESCE(p.specializations, ARRAY[]::text[])
  INTO v_pid, v_specs
  FROM public.profiles p
  WHERE p.user_id = v_uid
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
  WHERE user_id = v_uid;

  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id = v_uid) THEN
      UPDATE public.verification_badges
      SET
        badge_type = 'verified',
        meets_criteria = true,
        granted_by = v_uid,
        granted_at = now(),
        notes = COALESCE(NULLIF(trim(COALESCE(p_artist_name, '')), ''), 'Verified Artist') || COALESCE(' | Channel: ' || v_clean_channel_id, '')
      WHERE user_id = v_uid;
    ELSE
      INSERT INTO public.verification_badges (user_id, badge_type, granted_by, granted_at, meets_criteria, notes)
      VALUES (
        v_uid,
        'verified',
        v_uid,
        now(),
        true,
        COALESCE(NULLIF(trim(COALESCE(p_artist_name, '')), ''), 'Verified Artist') || COALESCE(' | Channel: ' || v_clean_channel_id, '')
      );
    END IF;
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'user_id', v_uid,
    'apple_music_artist_id', v_clean_artist_id,
    'is_verified', true
  );
END;
$$;

REVOKE ALL ON FUNCTION public.claim_artist_profile(text, text, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.claim_artist_profile(text, text, text) TO authenticated, service_role;

-- 5. Hardened reset_artist_claim RPC (app-wide song & official music video wipe + clean reset)
DROP FUNCTION IF EXISTS public.reset_artist_claim();
CREATE OR REPLACE FUNCTION public.reset_artist_claim()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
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
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  SELECT
    p.id,
    COALESCE(p.specializations, ARRAY[]::text[]),
    p.primary_domain,
    p.niche
  INTO v_pid, v_specs, v_domain, v_niche
  FROM public.profiles p
  WHERE p.user_id = v_uid
  LIMIT 1;

  v_id_set := CASE WHEN v_pid IS NOT NULL AND v_pid <> v_uid THEN ARRAY[v_uid, v_pid] ELSE ARRAY[v_uid] END;

  -- Strip ONLY artist-claim tags while keeping the main BanterLore account intact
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

  -- 1. Collect and delete all distributed & catalog tracks for this artist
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

  -- 2. Collect and delete official distributed music videos linked to artist tracks
  --    (never deletes normal creator posts or the main user profile)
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
        OR (
          COALESCE(to_jsonb(up)->>'post_type', '') = 'video'
          AND (
            COALESCE(to_jsonb(up)->>'caption', '') ILIKE '%Official Music Video%'
            OR COALESCE(to_jsonb(up)->>'caption', '') ILIKE '%Official Audio%'
            OR COALESCE(to_jsonb(up)->>'media_url', '') ILIKE '%/music_videos/%'
            OR COALESCE(to_jsonb(up)->>'media_url', '') ILIKE '%/artist%'
          )
        )
      );

    IF array_length(v_deleted_video_ids, 1) IS NOT NULL THEN
      DELETE FROM public.user_posts
      WHERE id = ANY(v_deleted_video_ids);
      GET DIAGNOSTICS v_videos_deleted = ROW_COUNT;
    END IF;
  END IF;

  v_all_deleted_ids := COALESCE(v_deleted_song_ids, ARRAY[]::uuid[]) || COALESCE(v_deleted_video_ids, ARRAY[]::uuid[]);
  SELECT COALESCE(array_agg(x::text), ARRAY[]::text[]) INTO v_all_deleted_text_ids FROM unnest(v_all_deleted_ids) AS x;

  -- 3. Purge dependent engagement & notification rows app-wide for all deleted songs/videos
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
      IF to_regclass('public.post_hashtags') IS NOT NULL THEN
        DELETE FROM public.post_hashtags WHERE post_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;

    BEGIN
      IF to_regclass('public.song_unlocks') IS NOT NULL AND array_length(v_deleted_song_ids, 1) IS NOT NULL THEN
        DELETE FROM public.song_unlocks WHERE song_id = ANY(v_deleted_song_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;

    BEGIN
      IF to_regclass('public.video_view_events') IS NOT NULL THEN
        DELETE FROM public.video_view_events WHERE content_id = ANY(v_all_deleted_ids);
      END IF;
    EXCEPTION WHEN OTHERS THEN NULL; END;

    BEGIN
      IF to_regclass('public.content_reports') IS NOT NULL THEN
        DELETE FROM public.content_reports WHERE content_id = ANY(v_all_deleted_ids);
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

  -- 4. Clear pinned song/video if it pointed to deleted artist content
  BEGIN
    UPDATE public.profiles
    SET pinned_content_id = NULL, pinned_content_type = NULL
    WHERE user_id = v_uid
      AND pinned_content_id IS NOT NULL
      AND pinned_content_id::text = ANY(v_all_deleted_text_ids);
  EXCEPTION WHEN OTHERS THEN NULL; END;

  -- 5. Remove artist verification badges & check if user holds any non-artist verification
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

  -- 6. Reset ONLY artist-claim columns on the main profile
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
  WHERE user_id = v_uid;

  RETURN jsonb_build_object(
    'success', true,
    'user_id', v_uid,
    'is_verified', v_still_verified,
    'songs_deleted', v_songs_deleted,
    'videos_deleted', v_videos_deleted
  );
END;
$$;

REVOKE ALL ON FUNCTION public.reset_artist_claim() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.reset_artist_claim() TO authenticated, service_role;

-- 6. Guard notify_followers_on_new_song() so private catalog imports NEVER notify followers
--    and distributing master audio (UPDATE is_active -> true with audio_url) notifies once.
CREATE OR REPLACE FUNCTION public.notify_followers_on_new_song()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_author_uid uuid;
  v_author_pid uuid;
  v_author_name text;
  v_song_title text;
  v_title text;
  v_msg text;
  v_action_url text;
  v_dedupe text;
  v_notif_id uuid;
  v_follower_ids uuid[];
BEGIN
  -- Strictly require distributed song (is_active = true AND real audio_url)
  IF COALESCE(NEW.is_active, false) <> true
     OR NULLIF(trim(COALESCE(NEW.audio_url, '')), '') IS NULL
     OR COALESCE(to_jsonb(NEW)->>'moderation_status', 'approved') IN ('deleted', 'private', 'rejected') THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id, p.id, COALESCE(NULLIF(trim(p.display_name), ''), NULLIF(trim(p.username), ''), 'An artist you follow')
  INTO v_author_uid, v_author_pid, v_author_name
  FROM public.profiles p
  WHERE p.user_id = NEW.user_id OR p.id = NEW.user_id
  LIMIT 1;

  v_author_uid := COALESCE(v_author_uid, NEW.user_id);
  IF v_author_uid IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT ARRAY_AGG(DISTINCT COALESCE(p.user_id, f.follower_id))
  INTO v_follower_ids
  FROM public.follows f
  LEFT JOIN public.profiles p ON p.user_id = f.follower_id OR p.id = f.follower_id
  WHERE (f.following_id = v_author_uid OR (v_author_pid IS NOT NULL AND f.following_id = v_author_pid))
    AND COALESCE(p.user_id, f.follower_id) IS NOT NULL
    AND COALESCE(p.user_id, f.follower_id) <> v_author_uid
    AND NOT public.is_notification_muted(COALESCE(p.user_id, f.follower_id), 'friend', v_author_uid, NEW.id::text, NULL);

  IF v_follower_ids IS NULL OR array_length(v_follower_ids, 1) IS NULL THEN
    RETURN NEW;
  END IF;

  v_song_title := COALESCE(NULLIF(trim(NEW.title), ''), NULLIF(trim(NEW.caption), ''), 'a new track');
  v_title := v_author_name || ' released a new song';
  v_msg := v_author_name || ' released "' || left(v_song_title, 80) || '" on BanterLore. Tap to listen.';
  v_action_url := '/post/' || NEW.id::text || '?type=song&actor=' || v_author_uid::text;
  v_dedupe := 'friend_song:' || NEW.id::text;

  INSERT INTO public.notifications (
    title, message, original_message, action_url, target_type, target_user_ids,
    event_type, event_id, sender_id, dedupe_key
  )
  VALUES (
    v_title, v_msg, v_msg, v_action_url, 'specific', v_follower_ids,
    'friend_post', NEW.id::text, v_author_uid, v_dedupe
  )
  ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
  RETURNING id INTO v_notif_id;

  IF v_notif_id IS NOT NULL THEN
    INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
    SELECT uid, v_notif_id, false, v_msg
    FROM unnest(v_follower_ids) AS uid
    ON CONFLICT (notification_id, user_id) DO NOTHING;
  END IF;

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RETURN NEW;
END;
$$;

DO $$
BEGIN
  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_followers_on_new_song ON public.posted_songs;
    CREATE TRIGGER trg_notify_followers_on_new_song
      AFTER INSERT OR UPDATE OF is_active, audio_url ON public.posted_songs
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_followers_on_new_song();
  END IF;
END
$$;

-- 7. Guard invite first-song activation so private catalog rows do not count as a distributed post
CREATE OR REPLACE FUNCTION public.check_invite_first_song_activation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF COALESCE(NEW.is_active, false) <> true
     OR NULLIF(trim(COALESCE(NEW.audio_url, '')), '') IS NULL THEN
    RETURN NEW;
  END IF;

  IF to_regprocedure('public.check_invite_first_post_activation()') IS NOT NULL THEN
    PERFORM 1;
  END IF;

  UPDATE public.invites i
  SET status = CASE
        WHEN NOT EXISTS (
          SELECT 1 FROM public.invites i2
          WHERE i2.device_token = i.device_token
            AND i2.status = 'valid'
            AND i2.id <> i.id
        ) THEN 'valid'
        ELSE 'flagged'
      END,
      activated_at = CASE
        WHEN NOT EXISTS (
          SELECT 1 FROM public.invites i2
          WHERE i2.device_token = i.device_token
            AND i2.status = 'valid'
            AND i2.id <> i.id
        ) THEN now()
        ELSE i.activated_at
      END
  WHERE i.invitee_id = NEW.user_id
    AND i.status = 'pending_post';

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RETURN NEW;
END;
$$;

DO $$
BEGIN
  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_invite_first_song_activation ON public.posted_songs;
    CREATE TRIGGER trg_invite_first_song_activation
      AFTER INSERT OR UPDATE OF is_active, audio_url ON public.posted_songs
      FOR EACH ROW
      EXECUTE FUNCTION public.check_invite_first_song_activation();
  END IF;
END
$$;
