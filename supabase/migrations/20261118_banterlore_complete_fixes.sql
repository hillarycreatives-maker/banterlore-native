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
  ADD COLUMN IF NOT EXISTS youtube_channel_id text;

ALTER TABLE public.profiles
  ALTER COLUMN is_public SET DEFAULT false;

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
CREATE OR REPLACE FUNCTION public.can_view_profile_content(p_profile_user_id text)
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
  IF p_profile_user_id IS NULL OR NULLIF(trim(p_profile_user_id), '') IS NULL THEN
    RETURN false;
  END IF;

  IF public.is_banterlore_owner(p_profile_user_id) OR public.is_platform_admin() THEN
    RETURN true;
  END IF;

  IF v_viewer IS NOT NULL AND public.is_blocked_between_caller(p_profile_user_id) THEN
    RETURN false;
  END IF;

  SELECT COALESCE(p.is_public, false)
  INTO v_is_public
  FROM public.profiles p
  WHERE p.user_id::text = p_profile_user_id
     OR p.id::text = p_profile_user_id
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
BEGIN
  IF to_regclass('public.follows') IS NOT NULL THEN
    -- Normalize any legacy profiles.id rows in follows -> canonical auth user_id
    -- (skip cleanly if a foreign key constraint points strictly to profiles.id)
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

    -- Allow reading follow relationships/counts on any visible profile (or caller's own follows)
    CREATE POLICY "follows_select_anon"
      ON public.follows
      FOR SELECT
      TO anon
      USING (
        public.can_view_profile_content(following_id::text)
        OR public.can_view_profile_content(follower_id::text)
      );

    CREATE POLICY "follows_select_authorized"
      ON public.follows
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(follower_id::text)
        OR public.is_banterlore_owner(following_id::text)
        OR public.is_platform_admin()
        OR public.can_view_profile_content(following_id::text)
        OR public.can_view_profile_content(follower_id::text)
      );

    CREATE POLICY "follows_insert_own"
      ON public.follows
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(follower_id::text)
        AND NOT public.same_banterlore_user(follower_id::text, following_id::text)
        AND NOT public.is_blocked_between_caller(following_id::text)
      );

    CREATE POLICY "follows_delete_own"
      ON public.follows
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(follower_id::text)
        OR public.is_banterlore_owner(following_id::text)
      );
  END IF;
END $$;

DROP FUNCTION IF EXISTS public.toggle_follow(uuid);
CREATE OR REPLACE FUNCTION public.toggle_follow(p_target_user_id uuid)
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
BEGIN
  IF v_caller_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF p_target_user_id IS NULL THEN
    RAISE EXCEPTION 'Target user is required' USING ERRCODE = '22023';
  END IF;

  SELECT p.id INTO v_caller_pid
  FROM public.profiles p
  WHERE p.user_id = v_caller_uid
  LIMIT 1;

  SELECT p.user_id, p.id
  INTO v_target_uid, v_target_pid
  FROM public.profiles p
  WHERE p.user_id = p_target_user_id OR p.id = p_target_user_id
  LIMIT 1;

  v_target_uid := COALESCE(v_target_uid, p_target_user_id);

  IF v_target_uid = v_caller_uid OR (v_caller_pid IS NOT NULL AND v_target_uid = v_caller_pid) THEN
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
    EXCEPTION WHEN foreign_key_violation THEN
      INSERT INTO public.follows (follower_id, following_id)
      VALUES (COALESCE(v_caller_pid, v_caller_uid), COALESCE(v_target_pid, v_target_uid))
      ON CONFLICT DO NOTHING;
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

REVOKE ALL ON FUNCTION public.toggle_follow(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.toggle_follow(uuid) TO authenticated, service_role;

DROP FUNCTION IF EXISTS public.get_follow_counts(uuid);
CREATE OR REPLACE FUNCTION public.get_follow_counts(p_user_id uuid)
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
BEGIN
  IF p_user_id IS NULL THEN
    RETURN jsonb_build_object('followers_count', 0, 'following_count', 0);
  END IF;

  SELECT p.user_id, p.id INTO v_uid, v_pid
  FROM public.profiles p
  WHERE p.user_id = p_user_id OR p.id = p_user_id
  LIMIT 1;

  v_uid := COALESCE(v_uid, p_user_id);
  v_ids := CASE WHEN v_pid IS NOT NULL AND v_pid <> v_uid THEN ARRAY[v_uid, v_pid] ELSE ARRAY[v_uid] END;

  SELECT COUNT(*) INTO v_followers FROM public.follows WHERE following_id = ANY(v_ids);
  SELECT COUNT(*) INTO v_following FROM public.follows WHERE follower_id = ANY(v_ids);

  RETURN jsonb_build_object(
    'followers_count', v_followers,
    'following_count', v_following
  );
END;
$$;

REVOKE ALL ON FUNCTION public.get_follow_counts(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_follow_counts(uuid) TO anon, authenticated, service_role;


-- ============================================================================
-- 4. HARDENED CONTACT MATCHING (NEVER SELF, NEVER SAME PHONE, ONLY PUBLIC)
-- ============================================================================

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
-- 5. FIX sync_personal_social_alerts (NEVER SET sender_id = RECIPIENT v_uid;
--    ROUTE GENERIC HIGHLIGHTS TO '/'; CLEAN UP EXISTING BROKEN ROWS)
-- ============================================================================

-- Remove self-sender notifications & repair broken daily_highlight action_urls
UPDATE public.notifications
SET sender_id = NULL
WHERE sender_id IS NOT NULL
  AND target_user_ids IS NOT NULL
  AND array_length(target_user_ids, 1) = 1
  AND sender_id = target_user_ids[1]
  AND event_type IN ('daily_highlight', 'trending_post', 'trend_alert', 'suggestion', 'friend_like', 'friend_activity');

UPDATE public.notifications
SET action_url = '/'
WHERE event_type IN ('daily_highlight', 'suggestion')
   OR (lower(COALESCE(title, '')) LIKE '%time for a laugh%' AND COALESCE(action_url, '') IN ('', '/notifications', '/notifications/link'));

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
  v_now timestamptz := now();
  v_today text := to_char(v_now AT TIME ZONE 'UTC', 'YYYY-MM-DD');
  v_notif_id uuid;
  v_created jsonb := '[]'::jsonb;
  v_friend_rec record;
  v_like_rec record;
  v_trend_rec record;
  v_highlight_rec record;
  v_friend_name text;
  v_dedupe text;
  v_inserted_count integer := 0;
  v_already_exists boolean;
BEGIN
  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('generated', 0, 'created', '[]'::jsonb);
  END IF;

  -- A) Friends / People You Interact With - Unread Recent Posts (last 24h)
  FOR v_friend_rec IN
    SELECT DISTINCT ON (up.id)
      up.id AS post_id,
      COALESCE(fp.user_id, up.user_id) AS creator_id,
      COALESCE(NULLIF(trim(fp.display_name), ''), NULLIF(trim(fp.username), ''), 'Someone you follow') AS creator_name,
      up.caption
    FROM public.user_posts up
    LEFT JOIN public.profiles fp ON (fp.user_id = up.user_id OR fp.id = up.user_id)
    WHERE up.created_at >= v_now - interval '24 hours'
      AND COALESCE(up.moderation_status, 'active') <> 'deleted'
      AND COALESCE(up.user_id, '00000000-0000-0000-0000-000000000000'::uuid) <> v_uid
      AND COALESCE(fp.user_id, up.user_id) <> v_uid
      AND NOT (up.id = ANY(COALESCE(p_watched_post_ids, ARRAY[]::uuid[])))
      AND NOT EXISTS (
        SELECT 1 FROM public.post_views pv
        WHERE pv.post_id = up.id AND pv.viewer_id = v_uid
      )
      AND (
        EXISTS (
          SELECT 1 FROM public.follows f
          WHERE f.follower_id = v_uid AND f.following_id IN (up.user_id, fp.user_id, fp.id)
        )
        OR EXISTS (
          SELECT 1 FROM public.direct_messages dm
          WHERE (dm.sender_id = v_uid AND dm.receiver_id IN (up.user_id, fp.user_id))
             OR (dm.receiver_id = v_uid AND dm.sender_id IN (up.user_id, fp.user_id))
        )
      )
      AND NOT public.is_notif_muted_for_user(v_uid, 'friend_activity', COALESCE(fp.user_id, up.user_id)::text, up.id::text)
    ORDER BY up.id, up.created_at DESC
    LIMIT 2
  LOOP
    v_dedupe := 'friend_post:' || v_uid::text || ':' || v_friend_rec.post_id::text;
    SELECT EXISTS(SELECT 1 FROM public.notifications WHERE dedupe_key = v_dedupe) INTO v_already_exists;
    IF NOT v_already_exists THEN
      INSERT INTO public.notifications (title, message, original_message, action_url, target_type, target_user_ids, event_type, event_id, sender_id, dedupe_key)
      VALUES (
        'New Post from ' || v_friend_rec.creator_name,
        v_friend_rec.creator_name || ' just shared a new post on BanterLore. Tap to watch!',
        v_friend_rec.creator_name || ' just shared a new post on BanterLore. Tap to watch!',
        '/post/' || v_friend_rec.post_id::text,
        'specific',
        ARRAY[v_uid],
        'friend_activity',
        v_friend_rec.post_id::text,
        v_friend_rec.creator_id,
        v_dedupe
      ) RETURNING id INTO v_notif_id;

      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_uid, v_notif_id, false, v_friend_rec.creator_name || ' just shared a new post on BanterLore. Tap to watch!')
      ON CONFLICT (notification_id, user_id) DO NOTHING;

      v_inserted_count := v_inserted_count + 1;
      v_created := v_created || jsonb_build_object(
        'title', 'New Post from ' || v_friend_rec.creator_name,
        'message', v_friend_rec.creator_name || ' just shared a new post on BanterLore. Tap to watch!',
        'action_url', '/post/' || v_friend_rec.post_id::text,
        'event_type', 'friend_activity'
      );
    END IF;
  END LOOP;

  -- B) Friend Liked a Post (never attach recipient as sender!)
  SELECT
    up.id AS post_id,
    COALESCE(fp.user_id, f_actor.user_id) AS friend_uid,
    COALESCE(NULLIF(trim(fp.display_name), ''), NULLIF(trim(fp.username), ''), 'Your friend') AS friend_name
  INTO v_like_rec
  FROM public.reactions rx
  JOIN public.user_posts up ON up.id = rx.content_id
  JOIN public.profiles f_actor ON (f_actor.user_id = rx.user_id OR f_actor.id = rx.user_id)
  LEFT JOIN public.profiles fp ON fp.user_id = f_actor.user_id
  WHERE rx.created_at >= v_now - interval '24 hours'
    AND f_actor.user_id <> v_uid
    AND up.user_id <> v_uid
    AND COALESCE(up.moderation_status, 'active') <> 'deleted'
    AND NOT (up.id = ANY(COALESCE(p_watched_post_ids, ARRAY[]::uuid[])))
    AND NOT EXISTS (
      SELECT 1 FROM public.post_views pv
      WHERE pv.post_id = up.id AND pv.viewer_id = v_uid
    )
    AND EXISTS (
      SELECT 1 FROM public.follows f
      WHERE f.follower_id = v_uid AND f.following_id IN (f_actor.user_id, f_actor.id)
    )
    AND NOT public.is_notif_muted_for_user(v_uid, 'friend_like', f_actor.user_id::text, up.id::text)
  ORDER BY rx.created_at DESC
  LIMIT 1;

  IF v_like_rec.post_id IS NOT NULL THEN
    v_dedupe := 'friend_like:' || v_uid::text || ':' || v_like_rec.post_id::text;
    SELECT EXISTS(SELECT 1 FROM public.notifications WHERE dedupe_key = v_dedupe) INTO v_already_exists;
    IF NOT v_already_exists THEN
      INSERT INTO public.notifications (title, message, original_message, action_url, target_type, target_user_ids, event_type, event_id, sender_id, dedupe_key)
      VALUES (
        v_like_rec.friend_name || ' liked a post',
        v_like_rec.friend_name || ' reacted to a post on BanterLore. See why everyone loves it!',
        v_like_rec.friend_name || ' reacted to a post on BanterLore. See why everyone loves it!',
        '/post/' || v_like_rec.post_id::text,
        'specific',
        ARRAY[v_uid],
        'friend_activity',
        v_like_rec.post_id::text,
        v_like_rec.friend_uid,
        v_dedupe
      ) RETURNING id INTO v_notif_id;

      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_uid, v_notif_id, false, v_like_rec.friend_name || ' reacted to a post on BanterLore. See why everyone loves it!')
      ON CONFLICT (notification_id, user_id) DO NOTHING;

      v_inserted_count := v_inserted_count + 1;
    END IF;
  END IF;

  -- C) Dynamic User-Relative Trending Post Notification (sender_id = creator or NULL, NEVER v_uid)
  SELECT
    tp.post_id,
    tp.creator_id,
    tp.score,
    up.caption
  INTO v_trend_rec
  FROM public.get_trending_posts_for_user(v_uid, p_watched_post_ids, 3) tp
  JOIN public.user_posts up ON up.id = tp.post_id
  WHERE tp.score >= 30.0
    AND NOT public.is_notif_muted_for_user(v_uid, 'trend_alert', tp.creator_id::text, tp.post_id::text)
  ORDER BY tp.score DESC
  LIMIT 1;

  IF v_trend_rec.post_id IS NOT NULL THEN
    v_dedupe := 'trend_alert:' || v_uid::text || ':' || v_trend_rec.post_id::text || ':' || v_today;
    SELECT EXISTS(SELECT 1 FROM public.notifications WHERE dedupe_key = v_dedupe) INTO v_already_exists;
    IF NOT v_already_exists THEN
      SELECT NULLIF(trim(COALESCE(p.display_name, p.username)), '')
      INTO v_friend_name
      FROM public.profiles p WHERE p.user_id = v_trend_rec.creator_id LIMIT 1;

      INSERT INTO public.notifications (title, message, original_message, action_url, target_type, target_user_ids, event_type, event_id, sender_id, dedupe_key)
      VALUES (
        'Trending on BanterLore right now',
        COALESCE(v_friend_name, 'A creator') || '''s banter is blowing up today! Tap to watch before you miss out.',
        COALESCE(v_friend_name, 'A creator') || '''s banter is blowing up today! Tap to watch before you miss out.',
        '/post/' || v_trend_rec.post_id::text,
        'specific',
        ARRAY[v_uid],
        'trend_alert',
        v_trend_rec.post_id::text,
        CASE WHEN v_trend_rec.creator_id IS DISTINCT FROM v_uid THEN v_trend_rec.creator_id ELSE NULL END,
        v_dedupe
      ) RETURNING id INTO v_notif_id;

      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_uid, v_notif_id, false, COALESCE(v_friend_name, 'A creator') || '''s banter is blowing up today! Tap to watch before you miss out.')
      ON CONFLICT (notification_id, user_id) DO NOTHING;

      v_inserted_count := v_inserted_count + 1;
      v_created := v_created || jsonb_build_object(
        'title', 'Trending on BanterLore right now',
        'message', COALESCE(v_friend_name, 'A creator') || '''s banter is blowing up today! Tap to watch before you miss out.',
        'action_url', '/post/' || v_trend_rec.post_id::text,
        'event_type', 'trend_alert'
      );
    END IF;
  END IF;

  -- D) Once-Daily Highlight / "Time for a Laugh" -> ALWAYS opens Explore feed '/'
  IF NOT public.is_notif_muted_for_user(v_uid, 'daily_highlight', NULL, NULL) THEN
    v_dedupe := 'daily_highlight:' || v_uid::text || ':' || v_today;
    SELECT EXISTS(SELECT 1 FROM public.notifications WHERE dedupe_key = v_dedupe) INTO v_already_exists;
    IF NOT v_already_exists THEN
      SELECT tp.post_id, tp.creator_id
      INTO v_highlight_rec
      FROM public.get_trending_posts_for_user(v_uid, p_watched_post_ids, 5) tp
      LIMIT 1;

      INSERT INTO public.notifications (title, message, original_message, action_url, target_type, target_user_ids, event_type, event_id, sender_id, dedupe_key)
      VALUES (
        'Time for a Laugh on BanterLore',
        'Fresh comedy, creator banter, and stories you haven''t watched yet are waiting on your feed.',
        'Fresh comedy, creator banter, and stories you haven''t watched yet are waiting on your feed.',
        '/',
        'specific',
        ARRAY[v_uid],
        'daily_highlight',
        COALESCE(v_highlight_rec.post_id::text, v_today),
        NULL,
        v_dedupe
      ) RETURNING id INTO v_notif_id;

      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_uid, v_notif_id, false, 'Fresh comedy, creator banter, and stories you haven''t watched yet are waiting on your feed.')
      ON CONFLICT (notification_id, user_id) DO NOTHING;

      v_inserted_count := v_inserted_count + 1;
      v_created := v_created || jsonb_build_object(
        'title', 'Time for a Laugh on BanterLore',
        'message', 'Fresh comedy, creator banter, and stories you haven''t watched yet are waiting on your feed.',
        'action_url', '/',
        'event_type', 'daily_highlight'
      );
    END IF;
  END IF;

  RETURN jsonb_build_object(
    'generated', v_inserted_count,
    'created', v_created
  );
END;
$$;

REVOKE ALL ON FUNCTION public.sync_personal_social_alerts(uuid[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_personal_social_alerts(uuid[]) TO authenticated;

COMMIT;
