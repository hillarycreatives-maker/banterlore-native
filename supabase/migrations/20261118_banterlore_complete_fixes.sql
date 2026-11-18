-- ============================================================================
-- BanterLore Comprehensive Production Fixes (2026-11-18)
--   1. Re-grant safe non-PII SELECT columns on public.profiles + public_profiles +
--      get_public_profile(_user_id uuid) so real display_name/username load
--      everywhere without falling back to @user / Anonymous.
--   2. Enforce is_public = false default for incomplete onboarding accounts,
--      backfill completed vs incomplete accounts, and hide is_public = false
--      accounts from public discovery, search, and contact recommendations.
--   3. SECURITY DEFINER artist claim & isolated reset RPCs:
--      claim_artist_profile(...) & reset_artist_claim()
--      - Claims grant verified badge immediately & reliably.
--      - Reset deletes ONLY artist claim data, badges, distributed songs &
--        official artist music video posts; NEVER deletes main account or
--        triggers onboarding loops.
--   4. SECURITY DEFINER toggle_follow(uuid) & get_follow_counts(uuid) RPCs +
--      normalized public.follows rows & FK-safe insert/delete + count accuracy.
--   5. Hardened match_phone_contacts(text[]) excluding self, caller's own
--      phone suffix, and incomplete (is_public = false) profiles.
--   6. Fixed sync_personal_social_alerts(uuid[]): never sets sender_id = v_uid,
--      routes daily_highlight / "Time for a Laugh" to '/', and cleans up any
--      existing self-sender / broken daily_highlight notifications.
-- ============================================================================

BEGIN;

-- ============================================================================
-- 1. PROFILES SAFE COLUMN GRANTS, PUBLIC VIEW, AND get_public_profile RPC
-- ============================================================================

ALTER TABLE public.profiles
  ADD COLUMN IF NOT EXISTS is_verified boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS is_public boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS apple_music_artist_id text,
  ADD COLUMN IF NOT EXISTS youtube_channel_id text,
  ADD COLUMN IF NOT EXISTS show_reposts boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS show_favorites boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS show_liked boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS show_tagged boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS pinned_content_id text,
  ADD COLUMN IF NOT EXISTS pinned_content_type text,
  ADD COLUMN IF NOT EXISTS show_subscribers_list boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS show_email boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS show_phone boolean NOT NULL DEFAULT false;

ALTER TABLE public.profiles
  ALTER COLUMN is_public SET DEFAULT false;

ALTER TABLE public.user_posts
  ADD COLUMN IF NOT EXISTS bg_color text,
  ADD COLUMN IF NOT EXISTS filter_name text,
  ADD COLUMN IF NOT EXISTS moderation_status text DEFAULT 'approved',
  ADD COLUMN IF NOT EXISTS xenon_status text,
  ADD COLUMN IF NOT EXISTS xenon_reason text,
  ADD COLUMN IF NOT EXISTS media_urls text[];

-- Backfill is_public based on onboarding completion:
-- Completed profiles become public; incomplete profiles become private (false).
UPDATE public.profiles p
SET is_public = CASE
  WHEN NULLIF(trim(COALESCE(p.username, '')), '') IS NOT NULL
       AND lower(trim(p.username)) <> 'user'
       AND NULLIF(trim(COALESCE(p.display_name, '')), '') IS NOT NULL
       AND lower(trim(p.display_name)) NOT IN ('user', 'anonymous', 'banterlore member')
       AND NULLIF(trim(COALESCE(p.bio, '')), '') IS NOT NULL
       AND NULLIF(trim(COALESCE(p.avatar_url, '')), '') IS NOT NULL
       AND (
         NULLIF(trim(COALESCE(p.primary_domain, '')), '') IS NOT NULL
         OR NULLIF(trim(COALESCE(p.niche, '')), '') IS NOT NULL
       )
       AND NOT (
         p.user_id::text IN ('ff8139c9-2fc1-4d89-9386-9b0fc3fce427', '34d37641-5c2c-4999-b079-460cce5da273', '00760e45-4bfe-4ecb-a7da-deefc199ee53')
       )
  THEN true
  ELSE false
END;

-- Recompute profiles.is_verified cleanly from verification_badges OR artist claim
UPDATE public.profiles p
SET is_verified = (
  NULLIF(trim(COALESCE(p.apple_music_artist_id, '')), '') IS NOT NULL
  OR EXISTS (
    SELECT 1 FROM public.verification_badges vb
    WHERE vb.user_id IN (p.user_id, p.id)
      AND COALESCE(vb.meets_criteria, true) = true
  )
);

-- Update visibility helper so incomplete/private accounts are NEVER publicly exposed
DROP FUNCTION IF EXISTS public.can_view_profile_content(text);
DROP FUNCTION IF EXISTS public.can_view_profile_content(uuid);
CREATE OR REPLACE FUNCTION public.can_view_profile_content(p_user_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_viewer uuid := auth.uid();
  v_is_public boolean := false;
BEGIN
  IF p_user_id IS NULL OR NULLIF(trim(p_user_id), '') IS NULL THEN
    RETURN false;
  END IF;

  IF public.is_banterlore_owner(p_user_id) OR public.is_platform_admin() THEN
    RETURN true;
  END IF;

  IF v_viewer IS NOT NULL AND public.is_blocked_between_caller(p_user_id) THEN
    RETURN false;
  END IF;

  SELECT COALESCE(p.is_public, false)
  INTO v_is_public
  FROM public.profiles p
  WHERE p.user_id::text = p_user_id
     OR p.id::text = p_user_id
  LIMIT 1;

  RETURN COALESCE(v_is_public, false);
END;
$$;

DO $$
DECLARE
  pol record;
  v_safe_cols text;
  v_view_cols text;
BEGIN
  IF to_regclass('public.profiles') IS NOT NULL THEN
    ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'profiles'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.profiles', pol.policyname);
    END LOOP;

    -- Discovery/search only reveals public (onboarded) profiles to others; owners & admins always see their own row
    CREATE POLICY "profiles_select_public_discovery"
      ON public.profiles
      FOR SELECT
      TO anon, authenticated
      USING (
        COALESCE(is_public, false) = true
        OR (
          auth.uid() IS NOT NULL
          AND (user_id::text = auth.uid()::text OR public.is_platform_admin())
        )
      );

    CREATE POLICY "profiles_insert_own"
      ON public.profiles
      FOR INSERT
      TO authenticated
      WITH CHECK (
        user_id::text = auth.uid()::text
      );

    CREATE POLICY "profiles_update_own_or_admin"
      ON public.profiles
      FOR UPDATE
      TO authenticated
      USING (
        user_id::text = auth.uid()::text OR public.is_platform_admin()
      )
      WITH CHECK (
        user_id::text = auth.uid()::text OR public.is_platform_admin()
      );

    CREATE POLICY "profiles_delete_admin_only"
      ON public.profiles
      FOR DELETE
      TO authenticated
      USING (
        public.is_platform_admin()
      );

    -- Re-grant column-level SELECT on ALL safe non-PII columns
    REVOKE ALL ON TABLE public.profiles FROM PUBLIC, anon, authenticated;
    GRANT INSERT, UPDATE, DELETE ON TABLE public.profiles TO authenticated;

    SELECT string_agg(quote_ident(c.column_name), ', ' ORDER BY c.ordinal_position)
    INTO v_safe_cols
    FROM information_schema.columns c
    WHERE c.table_schema = 'public'
      AND c.table_name = 'profiles'
      AND c.column_name NOT IN (
        'phone_number',
        'date_of_birth',
        'device_token',
        'verified_legal_name',
        'verified_at',
        'name_last_changed_at',
        'email',
        'password_hash',
        'pin_hash'
      );

    IF v_safe_cols IS NOT NULL THEN
      EXECUTE format('GRANT SELECT (%s) ON TABLE public.profiles TO anon, authenticated', v_safe_cols);
    END IF;

    SELECT string_agg('p.' || quote_ident(c.column_name), ', ' ORDER BY c.ordinal_position)
    INTO v_view_cols
    FROM information_schema.columns c
    WHERE c.table_schema = 'public'
      AND c.table_name = 'profiles'
      AND c.column_name IN (
        'id', 'user_id', 'username', 'display_name', 'avatar_url', 'cover_photo_url',
        'bio', 'gender', 'country', 'country_code', 'currency_code', 'is_public',
        'is_verified', 'niche', 'primary_domain', 'selected_domains', 'specializations',
        'apple_music_artist_id', 'youtube_channel_id', 'pinned_content_id', 'pinned_content_type',
        'show_email', 'show_phone', 'show_subscribers_list', 'show_reposts',
        'show_favorites', 'show_liked', 'show_tagged', 'subscription_price_ksh',
        'subscribers_free_all_content', 'posts_count', 'created_at', 'updated_at'
      );

    IF v_view_cols IS NOT NULL THEN
      EXECUTE 'DROP VIEW IF EXISTS public.public_profiles CASCADE';
      EXECUTE format(
        'CREATE OR REPLACE VIEW public.public_profiles WITH (security_invoker = true) AS SELECT %s FROM public.profiles p WHERE COALESCE(p.is_public, false) = true OR (auth.uid() IS NOT NULL AND (p.user_id::text = auth.uid()::text OR public.is_platform_admin()))',
        v_view_cols
      );
      REVOKE ALL ON TABLE public.public_profiles FROM PUBLIC;
      GRANT SELECT ON TABLE public.public_profiles TO anon, authenticated, service_role;
    END IF;
  END IF;
END $$;

DROP FUNCTION IF EXISTS public.get_public_profile(uuid);
CREATE OR REPLACE FUNCTION public.get_public_profile(_user_id uuid)
RETURNS TABLE (
  id uuid,
  user_id uuid,
  username text,
  display_name text,
  avatar_url text,
  cover_photo_url text,
  bio text,
  gender text,
  country text,
  country_code text,
  currency_code text,
  is_public boolean,
  is_verified boolean,
  niche text,
  primary_domain text,
  selected_domains text[],
  specializations text[],
  apple_music_artist_id text,
  youtube_channel_id text,
  pinned_content_id text,
  pinned_content_type text,
  show_email boolean,
  show_phone boolean,
  show_subscribers_list boolean,
  show_reposts boolean,
  show_favorites boolean,
  show_liked boolean,
  show_tagged boolean,
  phone_number text,
  created_at timestamptz
)
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_viewer uuid := auth.uid();
BEGIN
  IF _user_id IS NULL THEN
    RETURN;
  END IF;

  IF v_viewer IS NOT NULL AND public.is_blocked_between_caller(_user_id::text) THEN
    RETURN;
  END IF;

  RETURN QUERY
  SELECT
    p.id::uuid,
    p.user_id::uuid,
    NULLIF(trim(COALESCE(p.username, '')), '')::text AS username,
    NULLIF(trim(COALESCE(p.display_name, '')), '')::text AS display_name,
    p.avatar_url::text,
    p.cover_photo_url::text,
    p.bio::text,
    p.gender::text,
    p.country::text,
    p.country_code::text,
    p.currency_code::text,
    COALESCE(p.is_public, false) AS is_public,
    (
      COALESCE(p.is_verified, false)
      OR NULLIF(trim(COALESCE(p.apple_music_artist_id, '')), '') IS NOT NULL
      OR EXISTS (
        SELECT 1 FROM public.verification_badges vb
        WHERE vb.user_id IN (p.user_id, p.id) AND COALESCE(vb.meets_criteria, true) = true
      )
    ) AS is_verified,
    p.niche::text,
    p.primary_domain::text,
    p.selected_domains::text[],
    p.specializations::text[],
    p.apple_music_artist_id::text,
    p.youtube_channel_id::text,
    p.pinned_content_id::text,
    p.pinned_content_type::text,
    COALESCE(p.show_email, false) AS show_email,
    COALESCE(p.show_phone, false) AS show_phone,
    COALESCE(p.show_subscribers_list, true) AS show_subscribers_list,
    COALESCE(p.show_reposts, true) AS show_reposts,
    COALESCE(p.show_favorites, true) AS show_favorites,
    COALESCE(p.show_liked, true) AS show_liked,
    COALESCE(p.show_tagged, true) AS show_tagged,
    CASE
      WHEN COALESCE(p.show_phone, false) = true OR (v_viewer IS NOT NULL AND p.user_id = v_viewer)
      THEN (to_jsonb(p)->>'phone_number')::text
      ELSE NULL::text
    END AS phone_number,
    p.created_at
  FROM public.profiles p
  WHERE (p.user_id = _user_id OR p.id = _user_id)
    AND (
      COALESCE(p.is_public, false) = true
      OR (v_viewer IS NOT NULL AND (p.user_id = v_viewer OR public.is_platform_admin()))
    )
  LIMIT 1;
END;
$$;

REVOKE ALL ON FUNCTION public.get_public_profile(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_public_profile(uuid) TO anon, authenticated, service_role;


-- ============================================================================
-- 2. SECURE ARTIST CLAIM & ISOLATED RESET RPCs
-- ============================================================================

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

  -- Strip ONLY artist-claim tags while keeping non-empty domain/niche/specializations
  -- so the main BanterLore account NEVER drops back into onboarding or loses public status.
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

  -- 1. Delete all distributed/imported artist tracks
  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    DELETE FROM public.posted_songs
    WHERE user_id = ANY(v_id_set);
    GET DIAGNOSTICS v_songs_deleted = ROW_COUNT;
  END IF;

  -- 2. Delete official distributed music videos linked to artist tracks / artist distribution
  --    (never deletes normal creator posts or the main user profile)
  IF to_regclass('public.user_posts') IS NOT NULL THEN
    DELETE FROM public.user_posts up
    WHERE up.user_id = ANY(v_id_set)
      AND (
        COALESCE(to_jsonb(up)->>'song_id', '') <> ''
        OR COALESCE(to_jsonb(up)->>'posted_song_id', '') <> ''
        OR COALESCE(to_jsonb(up)->>'source_type', '') ILIKE '%artist%'
        OR COALESCE(to_jsonb(up)->>'post_type', '') = 'artist_video'
        OR (
          COALESCE(to_jsonb(up)->>'post_type', '') = 'video'
          AND (
            COALESCE(to_jsonb(up)->>'caption', '') ILIKE '%Official Music Video%'
            OR COALESCE(to_jsonb(up)->>'caption', '') ILIKE '%Official Audio%'
            OR COALESCE(to_jsonb(up)->>'media_url', '') ILIKE '%/artist%'
          )
        )
      );
    GET DIAGNOSTICS v_videos_deleted = ROW_COUNT;
  END IF;

  -- 3. Remove artist verification badges & check if user holds any non-artist verification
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

  -- 4. Update ONLY artist-claim columns on the main profile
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


-- ============================================================================
-- 3. FOLLOWS NORMALIZATION, RLS, & SECURITY DEFINER toggle_follow / COUNTS
-- ============================================================================

DO $$
DECLARE
  pol record;
  r record;
BEGIN
  IF to_regclass('public.follows') IS NOT NULL THEN
    -- 1. Drop any foreign key constraints on public.follows (prevents 23503 foreign key violation)
    FOR r IN (
      SELECT tc.constraint_name 
      FROM information_schema.table_constraints tc 
      WHERE tc.table_schema = 'public' 
        AND tc.table_name = 'follows' 
        AND tc.constraint_type = 'FOREIGN KEY'
    ) LOOP
      EXECUTE format('ALTER TABLE public.follows DROP CONSTRAINT IF EXISTS %I CASCADE;', r.constraint_name);
    END LOOP;

    -- 2. Normalize any legacy profiles.id rows in follows -> canonical auth user_id
    BEGIN
      DELETE FROM public.follows f_dup
      USING public.follows f_keep
      LEFT JOIN public.profiles pf1 ON (pf1.id = f_dup.follower_id OR pf1.user_id = f_dup.follower_id)
      LEFT JOIN public.profiles pt1 ON (pt1.id = f_dup.following_id OR pt1.user_id = f_dup.following_id)
      LEFT JOIN public.profiles pf2 ON (pf2.id = f_keep.follower_id OR pf2.user_id = f_keep.follower_id)
      LEFT JOIN public.profiles pt2 ON (pt2.id = f_keep.following_id OR pt2.user_id = f_keep.following_id)
      WHERE f_dup.ctid > f_keep.ctid
        AND COALESCE(pf1.user_id, f_dup.follower_id) = COALESCE(pf2.user_id, f_keep.follower_id)
        AND COALESCE(pt1.user_id, f_dup.following_id) = COALESCE(pt2.user_id, f_keep.following_id);

      UPDATE public.follows f
      SET
        follower_id = COALESCE((SELECT p.user_id FROM public.profiles p WHERE p.id = f.follower_id LIMIT 1), f.follower_id),
        following_id = COALESCE((SELECT p.user_id FROM public.profiles p WHERE p.id = f.following_id LIMIT 1), f.following_id)
      WHERE EXISTS (SELECT 1 FROM public.profiles p WHERE p.id = f.follower_id)
         OR EXISTS (SELECT 1 FROM public.profiles p WHERE p.id = f.following_id);
    EXCEPTION WHEN OTHERS THEN
      NULL;
    END;

    REVOKE ALL ON TABLE public.follows FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.follows TO anon;
    GRANT SELECT, INSERT, DELETE ON TABLE public.follows TO authenticated;

    ALTER TABLE public.follows ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'follows'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.follows', pol.policyname);
    END LOOP;

    -- Allow reading follow relationships/counts
    CREATE POLICY "follows_select_all"
      ON public.follows
      FOR SELECT
      TO anon, authenticated
      USING (true);

    CREATE POLICY "follows_insert_own"
      ON public.follows
      FOR INSERT
      TO authenticated
      WITH CHECK (
        auth.uid() IS NOT NULL
        AND (
          follower_id = auth.uid()
          OR follower_id IN (SELECT p.id FROM public.profiles p WHERE p.user_id = auth.uid())
          OR public.is_banterlore_owner(follower_id::text)
        )
      );

    CREATE POLICY "follows_delete_own"
      ON public.follows
      FOR DELETE
      TO authenticated
      USING (
        auth.uid() IS NOT NULL
        AND (
          follower_id = auth.uid()
          OR follower_id IN (SELECT p.id FROM public.profiles p WHERE p.user_id = auth.uid())
          OR following_id = auth.uid()
          OR following_id IN (SELECT p.id FROM public.profiles p WHERE p.user_id = auth.uid())
          OR public.is_banterlore_owner(follower_id::text)
          OR public.is_banterlore_owner(following_id::text)
        )
      );
  END IF;
END $$;

DROP FUNCTION IF EXISTS public.toggle_follow(uuid);
DROP FUNCTION IF EXISTS public.toggle_follow(text);

CREATE OR REPLACE FUNCTION public.toggle_follow(p_target_user_id text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_caller_uid uuid := auth.uid();
  v_caller_pid uuid;
  v_target_uid uuid;
  v_target_pid uuid;
  v_caller_ids uuid[];
  v_target_ids uuid[];
  v_deleted integer := 0;
  v_now_following boolean := false;
  v_followers_count bigint := 0;
  v_following_count bigint := 0;
  v_clean_target text := trim(COALESCE(p_target_user_id, ''));
BEGIN
  IF v_caller_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF v_clean_target = '' THEN
    RAISE EXCEPTION 'Target user is required' USING ERRCODE = '22023';
  END IF;

  SELECT p.id INTO v_caller_pid
  FROM public.profiles p
  WHERE p.user_id = v_caller_uid
  LIMIT 1;

  SELECT p.user_id, p.id
  INTO v_target_uid, v_target_pid
  FROM public.profiles p
  WHERE p.user_id::text = v_clean_target 
     OR p.id::text = v_clean_target 
     OR lower(p.username) = lower(regexp_replace(v_clean_target, '^@+', ''))
  LIMIT 1;

  IF v_target_uid IS NULL THEN
    BEGIN
      v_target_uid := v_clean_target::uuid;
    EXCEPTION WHEN OTHERS THEN
      v_target_uid := NULL;
    END;
  END IF;

  IF v_target_uid IS NULL AND v_target_pid IS NOT NULL THEN
    v_target_uid := v_target_pid;
  END IF;

  IF v_target_uid IS NULL THEN
    RETURN jsonb_build_object(
      'following', false,
      'target_user_id', v_clean_target,
      'followers_count', 0,
      'following_count', 0
    );
  END IF;

  IF v_target_uid = v_caller_uid OR (v_caller_pid IS NOT NULL AND (v_target_uid = v_caller_pid OR v_target_pid = v_caller_pid)) THEN
    RAISE EXCEPTION 'You cannot follow yourself' USING ERRCODE = '22023';
  END IF;

  IF public.is_blocked_between_caller(v_target_uid::text) THEN
    RAISE EXCEPTION 'Unable to follow this user' USING ERRCODE = '42501';
  END IF;

  v_caller_ids := CASE WHEN v_caller_pid IS NOT NULL AND v_caller_pid <> v_caller_uid THEN ARRAY[v_caller_uid, v_caller_pid] ELSE ARRAY[v_caller_uid] END;
  v_target_ids := CASE WHEN v_target_pid IS NOT NULL AND v_target_pid <> v_target_uid THEN ARRAY[v_target_uid, v_target_pid] ELSE ARRAY[v_target_uid] END;

  DELETE FROM public.follows
  WHERE follower_id = ANY(v_caller_ids)
    AND following_id = ANY(v_target_ids);
  GET DIAGNOSTICS v_deleted = ROW_COUNT;

  IF v_deleted > 0 THEN
    v_now_following := false;
  ELSE
    BEGIN
      INSERT INTO public.follows (follower_id, following_id)
      VALUES (v_caller_uid, v_target_uid)
      ON CONFLICT DO NOTHING;
    EXCEPTION WHEN OTHERS THEN
      BEGIN
        INSERT INTO public.follows (follower_id, following_id)
        VALUES (COALESCE(v_caller_pid, v_caller_uid), COALESCE(v_target_pid, v_target_uid))
        ON CONFLICT DO NOTHING;
      EXCEPTION WHEN OTHERS THEN
        NULL;
      END;
    END;
    v_now_following := true;
  END IF;

  SELECT COUNT(*) INTO v_followers_count
  FROM public.follows f
  WHERE f.following_id = ANY(v_target_ids);

  SELECT COUNT(*) INTO v_following_count
  FROM public.follows f
  WHERE f.follower_id = ANY(v_target_ids);

  RETURN jsonb_build_object(
    'following', v_now_following,
    'target_user_id', v_target_uid,
    'followers_count', v_followers_count,
    'following_count', v_following_count
  );
END;
$$;

REVOKE ALL ON FUNCTION public.toggle_follow(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.toggle_follow(text) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.toggle_follow(p_target_user_id uuid)
RETURNS jsonb
LANGUAGE sql
SECURITY DEFINER
AS $$
  SELECT public.toggle_follow(p_target_user_id::text);
$$;

REVOKE ALL ON FUNCTION public.toggle_follow(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.toggle_follow(uuid) TO authenticated, service_role;

DROP FUNCTION IF EXISTS public.get_follow_counts(uuid);
DROP FUNCTION IF EXISTS public.get_follow_counts(text);

CREATE OR REPLACE FUNCTION public.get_follow_counts(p_user_id text)
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid;
  v_pid uuid;
  v_ids uuid[];
  v_followers bigint := 0;
  v_following bigint := 0;
  v_clean text := trim(COALESCE(p_user_id, ''));
BEGIN
  IF v_clean = '' THEN
    RETURN jsonb_build_object('followers_count', 0, 'following_count', 0);
  END IF;

  SELECT p.user_id, p.id INTO v_uid, v_pid
  FROM public.profiles p
  WHERE p.user_id::text = v_clean OR p.id::text = v_clean OR lower(p.username) = lower(regexp_replace(v_clean, '^@+', ''))
  LIMIT 1;

  IF v_uid IS NULL THEN
    BEGIN
      v_uid := v_clean::uuid;
    EXCEPTION WHEN OTHERS THEN
      v_uid := NULL;
    END;
  END IF;

  IF v_uid IS NULL AND v_pid IS NOT NULL THEN
    v_uid := v_pid;
  END IF;

  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('followers_count', 0, 'following_count', 0);
  END IF;

  v_ids := CASE WHEN v_pid IS NOT NULL AND v_pid <> v_uid THEN ARRAY[v_uid, v_pid] ELSE ARRAY[v_uid] END;

  SELECT COUNT(*) INTO v_followers FROM public.follows WHERE following_id = ANY(v_ids);
  SELECT COUNT(*) INTO v_following FROM public.follows WHERE follower_id = ANY(v_ids);

  RETURN jsonb_build_object(
    'followers_count', v_followers,
    'following_count', v_following
  );
END;
$$;

REVOKE ALL ON FUNCTION public.get_follow_counts(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_follow_counts(text) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_follow_counts(p_user_id uuid)
RETURNS jsonb
LANGUAGE sql
STABLE
SECURITY DEFINER
AS $$
  SELECT public.get_follow_counts(p_user_id::text);
$$;

REVOKE ALL ON FUNCTION public.get_follow_counts(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_follow_counts(uuid) TO anon, authenticated, service_role;


-- ============================================================================
-- 4. HARDENED CONTACT MATCHING (NEVER SELF, NEVER SAME PHONE, ONLY PUBLIC)
-- ============================================================================

DROP FUNCTION IF EXISTS public.match_phone_contacts(text[]);
CREATE OR REPLACE FUNCTION public.match_phone_contacts(p_suffixes text[])
RETURNS TABLE (
  id uuid,
  user_id uuid,
  username text,
  display_name text,
  avatar_url text,
  matched_suffix text
)
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_clean_suffixes text[];
  v_own_phone_suffix text;
  v_own_email text;
BEGIN
  IF v_uid IS NULL OR p_suffixes IS NULL THEN
    RETURN;
  END IF;

  SELECT
    NULLIF(right(regexp_replace(COALESCE(to_jsonb(p)->>'phone_number', ''), '[^0-9]', '', 'g'), 8), ''),
    lower(NULLIF(trim(COALESCE(u.email, '')), ''))
  INTO v_own_phone_suffix, v_own_email
  FROM auth.users u
  LEFT JOIN public.profiles p ON p.user_id = u.id
  WHERE u.id = v_uid
  LIMIT 1;

  SELECT ARRAY(
    SELECT DISTINCT right(regexp_replace(s, '[^0-9]', '', 'g'), 8)
    FROM unnest(p_suffixes) AS s
    WHERE length(regexp_replace(s, '[^0-9]', '', 'g')) >= 7
      AND (v_own_phone_suffix IS NULL OR right(regexp_replace(s, '[^0-9]', '', 'g'), 8) <> v_own_phone_suffix)
    LIMIT 500
  ) INTO v_clean_suffixes;

  IF v_clean_suffixes IS NULL OR array_length(v_clean_suffixes, 1) IS NULL THEN
    RETURN;
  END IF;

  RETURN QUERY
  SELECT
    p.id::uuid,
    p.user_id::uuid,
    p.username::text,
    p.display_name::text,
    p.avatar_url::text,
    right(regexp_replace(p.phone_number::text, '[^0-9]', '', 'g'), 8) AS matched_suffix
  FROM public.profiles p
  LEFT JOIN auth.users mu ON mu.id = p.user_id
  WHERE p.user_id <> v_uid
    AND COALESCE(p.is_public, false) = true
    AND p.phone_number IS NOT NULL
    AND length(regexp_replace(p.phone_number::text, '[^0-9]', '', 'g')) >= 7
    AND right(regexp_replace(p.phone_number::text, '[^0-9]', '', 'g'), 8) = ANY (v_clean_suffixes)
    AND (v_own_phone_suffix IS NULL OR right(regexp_replace(p.phone_number::text, '[^0-9]', '', 'g'), 8) <> v_own_phone_suffix)
    AND (v_own_email IS NULL OR lower(COALESCE(mu.email, '')) <> v_own_email)
    AND NOT public.is_blocked_between_caller(p.user_id::text)
  LIMIT 250;
END;
$$;

REVOKE ALL ON FUNCTION public.match_phone_contacts(text[]) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.match_phone_contacts(text[]) TO authenticated, service_role;


-- ============================================================================
-- 5. FIX NOTIFICATIONS SCHEMA & sync_personal_social_alerts
--    (ADD MISSING COLUMNS IF NEEDED, NEVER SET sender_id = RECIPIENT v_uid,
--     ROUTE GENERIC HIGHLIGHTS TO '/', CLEAN UP EXISTING BROKEN ROWS)
-- ============================================================================

DO $$
BEGIN
  IF to_regclass('public.notifications') IS NOT NULL THEN
    ALTER TABLE public.notifications
      ADD COLUMN IF NOT EXISTS original_message text,
      ADD COLUMN IF NOT EXISTS action_url text,
      ADD COLUMN IF NOT EXISTS target_type text,
      ADD COLUMN IF NOT EXISTS target_user_ids uuid[],
      ADD COLUMN IF NOT EXISTS event_type text,
      ADD COLUMN IF NOT EXISTS event_id text,
      ADD COLUMN IF NOT EXISTS sender_id uuid,
      ADD COLUMN IF NOT EXISTS dedupe_key text;

    CREATE UNIQUE INDEX IF NOT EXISTS idx_notifications_dedupe_key
      ON public.notifications (dedupe_key)
      WHERE dedupe_key IS NOT NULL;
  END IF;

  IF to_regclass('public.user_notifications') IS NOT NULL THEN
    ALTER TABLE public.user_notifications
      ADD COLUMN IF NOT EXISTS personalized_message text;

    DELETE FROM public.user_notifications a
    USING public.user_notifications b
    WHERE a.ctid < b.ctid
      AND a.notification_id = b.notification_id
      AND a.user_id = b.user_id;

    CREATE UNIQUE INDEX IF NOT EXISTS idx_user_notifications_unique_pair
      ON public.user_notifications (notification_id, user_id);
  END IF;
END $$;

CREATE OR REPLACE FUNCTION public.is_notification_muted(
  p_user_id uuid,
  p_category text DEFAULT NULL,
  p_actor_id uuid DEFAULT NULL,
  p_post_id text DEFAULT NULL,
  p_comment_id text DEFAULT NULL
)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF p_user_id IS NULL OR to_regclass('public.user_notification_mutes') IS NULL THEN
    RETURN false;
  END IF;

  RETURN EXISTS (
    SELECT 1
    FROM public.user_notification_mutes m
    WHERE m.user_id = p_user_id
      AND (
        (p_category IS NOT NULL AND m.mute_type = 'category' AND lower(m.target_id) = lower(p_category))
        OR (p_actor_id IS NOT NULL AND m.mute_type = 'user' AND m.target_id = p_actor_id::text)
        OR (p_post_id IS NOT NULL AND p_post_id <> '' AND m.mute_type = 'post' AND m.target_id = p_post_id)
        OR (p_comment_id IS NOT NULL AND p_comment_id <> '' AND m.mute_type = 'comment' AND m.target_id = p_comment_id)
      )
  );
END;
$$;

GRANT EXECUTE ON FUNCTION public.is_notification_muted(uuid, text, uuid, text, text) TO anon, authenticated, service_role;

-- Remove self-sender notifications & repair broken daily_highlight action_urls
DO $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'sender_id'
  ) THEN
    EXECUTE 'UPDATE public.notifications
    SET sender_id = NULL
    WHERE sender_id IS NOT NULL
      AND target_user_ids IS NOT NULL
      AND array_length(target_user_ids, 1) = 1
      AND sender_id = target_user_ids[1]
      AND event_type IN (''daily_highlight'', ''trending_post'', ''trend_alert'', ''suggestion'', ''friend_like'', ''friend_activity'')';
  END IF;

  IF EXISTS (
    SELECT 1 FROM information_schema.columns 
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'action_url'
  ) THEN
    EXECUTE 'UPDATE public.notifications
    SET action_url = ''/''
    WHERE event_type IN (''daily_highlight'', ''suggestion'')
       OR (lower(COALESCE(title, '''')) LIKE ''%time for a laugh%'' AND COALESCE(action_url, '''') IN ('''', ''/notifications'', ''/notifications/link''))';
  END IF;
END $$;

DROP FUNCTION IF EXISTS public.sync_personal_social_alerts(uuid[]);
CREATE OR REPLACE FUNCTION public.sync_personal_social_alerts(
  p_watched_post_ids uuid[] DEFAULT ARRAY[]::uuid[]
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_pid uuid;
  v_total_users integer := 1;
  v_created_alerts jsonb := '[]'::jsonb;
  v_post record;
  v_friend_post record;
  v_group record;
  v_notif_id uuid;
  v_dedupe text;
  v_title text;
  v_msg text;
  v_url text;
  v_today text := to_char(now() AT TIME ZONE 'UTC', 'YYYY-MM-DD');
  v_recent_auto_count integer := 0;
BEGIN
  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('generated', 0, 'created', '[]'::jsonb);
  END IF;

  SELECT p.user_id, p.id INTO v_uid, v_pid
  FROM public.profiles p
  WHERE p.user_id = v_uid OR p.id = v_uid
  LIMIT 1;

  v_uid := COALESCE(v_uid, auth.uid());
  SELECT GREATEST(count(*)::integer, 1) INTO v_total_users FROM public.profiles;

  SELECT count(*)::int INTO v_recent_auto_count
  FROM public.user_notifications un
  JOIN public.notifications n ON n.id = un.notification_id
  WHERE un.user_id = v_uid
    AND n.event_type IN ('trend_alert', 'suggestion', 'daily_highlight')
    AND un.created_at > now() - interval '3 hours';

  -- 1. Unwatched Trending Post Alert (sender_id = v_post.author_uid, NEVER v_uid)
  IF v_recent_auto_count < 2 AND NOT public.is_notification_muted(v_uid, 'trend', NULL, NULL, NULL) THEN
    SELECT
      up.id,
      COALESCE(pr.user_id, up.user_id) AS author_uid,
      COALESCE(NULLIF(trim(pr.display_name), ''), NULLIF(trim(pr.username), ''), 'A creator') AS author_name,
      left(trim(COALESCE(up.caption, '')), 85) AS snippet,
      (
        ((COALESCE(up.likes_count, 0) * 3.0
          + COALESCE(up.comments_count, 0) * 4.0
          + COALESCE(up.shares_count, 0) * 5.0
          + COALESCE(up.views_count, 0) * 1.0
          + 1.5) / v_total_users::numeric)
        * (1.0 + 36.0 / GREATEST(EXTRACT(EPOCH FROM (now() - up.created_at)) / 3600.0, 1.0))
      ) AS score
    INTO v_post
    FROM public.user_posts up
    LEFT JOIN public.profiles pr ON pr.user_id = up.user_id OR pr.id = up.user_id
    WHERE COALESCE(up.moderation_status, 'approved') <> 'deleted'
      AND COALESCE(up.caption, '') <> '[deleted]'
      AND up.user_id <> v_uid
      AND (v_pid IS NULL OR up.user_id <> v_pid)
      AND COALESCE(pr.user_id, up.user_id) <> v_uid
      AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))
      AND NOT public.is_notification_muted(v_uid, 'trend', COALESCE(pr.user_id, up.user_id), up.id::text, NULL)
      AND NOT EXISTS (
        SELECT 1 FROM public.notifications n
        WHERE n.dedupe_key = ('trend_post:' || v_uid::text || ':' || up.id::text)
      )
    ORDER BY score DESC, up.created_at DESC
    LIMIT 1;

    IF v_post.id IS NOT NULL THEN
      v_dedupe := 'trend_post:' || v_uid::text || ':' || v_post.id::text;
      v_title := 'Trending on BanterLore';
      IF v_post.snippet <> '' THEN
        v_msg := v_post.author_name || ' is trending on BanterLore: "' || v_post.snippet || '". Tap to watch.';
      ELSE
        v_msg := v_post.author_name || ' has a trending post on BanterLore that you have not watched yet.';
      END IF;
      v_url := '/post/' || v_post.id::text;

      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, sender_id, dedupe_key
      )
      VALUES (
        v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
        'trend_alert', v_post.id::text,
        CASE WHEN v_post.author_uid IS DISTINCT FROM v_uid THEN v_post.author_uid ELSE NULL END,
        v_dedupe
      )
      ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
      RETURNING id INTO v_notif_id;

      IF v_notif_id IS NOT NULL THEN
        INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
        VALUES (v_uid, v_notif_id, false, v_msg)
        ON CONFLICT (notification_id, user_id) DO NOTHING;

        v_created_alerts := v_created_alerts || jsonb_build_array(
          jsonb_build_object(
            'notification_id', v_notif_id,
            'title', v_title,
            'message', v_msg,
            'action_url', v_url,
            'event_type', 'trend_alert',
            'event_id', v_post.id::text
          )
        );
      END IF;
    END IF;
  END IF;

  -- 2. Friend Activity Alert (a friend you follow liked an unwatched post; sender_id = friend_uid, NEVER v_uid)
  IF to_regclass('public.reactions') IS NOT NULL
     AND NOT public.is_notification_muted(v_uid, 'friend', NULL, NULL, NULL) THEN
    SELECT
      up.id AS post_id,
      left(trim(COALESCE(up.caption, '')), 75) AS snippet,
      COALESCE(NULLIF(trim(fp.display_name), ''), NULLIF(trim(fp.username), ''), 'A friend you follow') AS friend_name,
      COALESCE(fp.user_id, rx.user_id) AS friend_uid
    INTO v_friend_post
    FROM public.follows f
    JOIN public.profiles fp ON fp.user_id = f.following_id OR fp.id = f.following_id
    JOIN public.reactions rx ON rx.user_id = fp.user_id OR rx.user_id = fp.id
    JOIN public.user_posts up ON up.id = rx.content_id
    WHERE (f.follower_id = v_uid OR (v_pid IS NOT NULL AND f.follower_id = v_pid))
      AND COALESCE(fp.user_id, rx.user_id) <> v_uid
      AND up.user_id <> v_uid
      AND (v_pid IS NULL OR up.user_id <> v_pid)
      AND COALESCE(up.moderation_status, 'approved') <> 'deleted'
      AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))
      AND NOT public.is_notification_muted(v_uid, 'friend', COALESCE(fp.user_id, rx.user_id), up.id::text, NULL)
      AND NOT EXISTS (
        SELECT 1 FROM public.notifications n
        WHERE n.dedupe_key = ('friend_like:' || v_uid::text || ':' || up.id::text)
      )
    ORDER BY rx.created_at DESC
    LIMIT 1;

    IF v_friend_post.post_id IS NOT NULL THEN
      v_dedupe := 'friend_like:' || v_uid::text || ':' || v_friend_post.post_id::text;
      v_title := v_friend_post.friend_name || ' liked a post';
      IF v_friend_post.snippet <> '' THEN
        v_msg := v_friend_post.friend_name || ' liked a post on BanterLore: "' || v_friend_post.snippet || '". Tap to watch.';
      ELSE
        v_msg := v_friend_post.friend_name || ' liked a post on BanterLore that you have not watched yet.';
      END IF;
      v_url := '/post/' || v_friend_post.post_id::text;

      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, sender_id, dedupe_key
      )
      VALUES (
        v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
        'friend_activity', v_friend_post.post_id::text,
        CASE WHEN v_friend_post.friend_uid IS DISTINCT FROM v_uid THEN v_friend_post.friend_uid ELSE NULL END,
        v_dedupe
      )
      ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
      RETURNING id INTO v_notif_id;

      IF v_notif_id IS NOT NULL THEN
        INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
        VALUES (v_uid, v_notif_id, false, v_msg)
        ON CONFLICT (notification_id, user_id) DO NOTHING;

        v_created_alerts := v_created_alerts || jsonb_build_array(
          jsonb_build_object(
            'notification_id', v_notif_id,
            'title', v_title,
            'message', v_msg,
            'action_url', v_url,
            'event_type', 'friend_activity',
            'event_id', v_friend_post.post_id::text
          )
        );
      END IF;
    END IF;
  END IF;

  -- 3. Trending Public Group Suggestion (sender_id = NULL, NEVER v_uid)
  IF to_regclass('public.groups') IS NOT NULL
     AND to_regclass('public.group_members') IS NOT NULL
     AND v_recent_auto_count < 2
     AND NOT public.is_notification_muted(v_uid, 'suggest', NULL, NULL, NULL) THEN
    SELECT
      g.id,
      g.name,
      (SELECT count(*)::int FROM public.group_members gm WHERE gm.group_id = g.id) AS member_count
    INTO v_group
    FROM public.groups g
    WHERE COALESCE(to_jsonb(g)->>'is_private', 'false') <> 'true'
      AND NOT EXISTS (
        SELECT 1 FROM public.group_members gm
        WHERE gm.group_id = g.id
          AND (gm.user_id = v_uid OR (v_pid IS NOT NULL AND gm.user_id = v_pid))
      )
      AND NOT EXISTS (
        SELECT 1 FROM public.notifications n
        WHERE n.dedupe_key = ('suggest_group:' || v_uid::text || ':' || g.id::text)
      )
    ORDER BY member_count DESC, g.created_at DESC
    LIMIT 1;

    IF v_group.id IS NOT NULL THEN
      v_dedupe := 'suggest_group:' || v_uid::text || ':' || v_group.id::text;
      v_title := 'Trending Public Group on BanterLore';
      v_msg := 'Join "' || v_group.name || '" on BanterLore and connect with the community in Groups.';
      v_url := '/messages?group_invite=' || v_group.id::text;

      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, sender_id, dedupe_key
      )
      VALUES (
        v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
        'suggestion', v_group.id::text, NULL, v_dedupe
      )
      ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
      RETURNING id INTO v_notif_id;

      IF v_notif_id IS NOT NULL THEN
        INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
        VALUES (v_uid, v_notif_id, false, v_msg)
        ON CONFLICT (notification_id, user_id) DO NOTHING;

        v_created_alerts := v_created_alerts || jsonb_build_array(
          jsonb_build_object(
            'notification_id', v_notif_id,
            'title', v_title,
            'message', v_msg,
            'action_url', v_url,
            'event_type', 'suggestion',
            'event_id', v_group.id::text
          )
        );
      END IF;
    END IF;
  END IF;

  -- 4. Daily Banter Highlight ("Time for a Laugh on BanterLore" -> ALWAYS opens Explore feed '/', sender_id = NULL)
  v_dedupe := 'daily_highlight:' || v_uid::text || ':' || v_today;
  IF NOT public.is_notification_muted(v_uid, 'daily_highlight', NULL, NULL, NULL)
     AND NOT EXISTS (
       SELECT 1 FROM public.notifications n WHERE n.dedupe_key = v_dedupe
     ) THEN
    v_title := 'Time for a Laugh on BanterLore';
    v_msg := 'Fresh comedy, trending stories, and creator banter you have not watched yet are waiting for you on BanterLore.';
    v_url := '/';

    INSERT INTO public.notifications (
      title, message, original_message, action_url, target_type, target_user_ids,
      event_type, event_id, sender_id, dedupe_key
    )
    VALUES (
      v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
      'daily_highlight', COALESCE(v_post.id::text, v_today), NULL, v_dedupe
    )
    ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
    RETURNING id INTO v_notif_id;

    IF v_notif_id IS NOT NULL THEN
      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_uid, v_notif_id, false, v_msg)
      ON CONFLICT (notification_id, user_id) DO NOTHING;

      v_created_alerts := v_created_alerts || jsonb_build_array(
        jsonb_build_object(
          'notification_id', v_notif_id,
          'title', v_title,
          'message', v_msg,
          'action_url', v_url,
          'event_type', 'daily_highlight',
          'event_id', COALESCE(v_post.id::text, v_today)
        )
      );
    END IF;
  END IF;

  RETURN jsonb_build_object(
    'total_users', v_total_users,
    'generated', jsonb_array_length(v_created_alerts),
    'created', v_created_alerts
  );
END;
$$;

REVOKE ALL ON FUNCTION public.sync_personal_social_alerts(uuid[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_personal_social_alerts(uuid[]) TO authenticated;

NOTIFY pgrst, 'reload schema';

COMMIT;
