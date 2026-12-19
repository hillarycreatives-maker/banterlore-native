-- ============================================================================
-- BanterLore Profiles Display Name, is_artist & Discovery Fix (2026-12-19)
-- Safe & idempotent: can be run in Supabase SQL Editor anytime.
-- Fixes:
--   1. Adds missing `is_artist` column on public.profiles so feed, search,
--      live, and suggestions queries never fail with HTTP 400.
--   2. Backfills `is_artist` from apple_music_artist_id / primary_domain /
--      specializations / posted_songs.
--   3. Recovers real display_name / username for any rows accidentally stored
--      as "BanterLore Member", "User", "Anonymous", or blank.
--   4. Grants safe non-PII SELECT columns on public.profiles and relaxes
--      discovery RLS so real accounts with a name/username are visible even
--      if bio/avatar/niche aren't filled in yet.
--   5. Updates public.public_profiles view & public.get_public_profile(uuid)
--      RPC to include `is_artist` and reload PostgREST schema cache.
-- ============================================================================

BEGIN;

-- 1. Ensure is_artist and required profile columns exist
ALTER TABLE public.profiles
  ADD COLUMN IF NOT EXISTS is_artist boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS is_verified boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS is_public boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS apple_music_artist_id text,
  ADD COLUMN IF NOT EXISTS youtube_channel_id text,
  ADD COLUMN IF NOT EXISTS primary_domain text,
  ADD COLUMN IF NOT EXISTS selected_domains text[],
  ADD COLUMN IF NOT EXISTS specializations text[],
  ADD COLUMN IF NOT EXISTS niche text;

ALTER TABLE public.profiles
  ALTER COLUMN is_public SET DEFAULT true;

-- 2. Backfill is_artist accurately
UPDATE public.profiles p
SET is_artist = true
WHERE COALESCE(p.is_artist, false) = false
  AND (
    NULLIF(trim(COALESCE(p.apple_music_artist_id, '')), '') IS NOT NULL
    OR lower(trim(COALESCE(p.primary_domain, ''))) = 'music artist'
    OR (p.specializations IS NOT NULL AND 'Verified Artist' = ANY(p.specializations))
    OR EXISTS (
      SELECT 1 FROM public.posted_songs ps
      WHERE ps.user_id IN (p.user_id, p.id)
    )
  );

-- 3. Repair placeholder/blank display_name values from auth.users metadata or username
UPDATE public.profiles p
SET display_name = COALESCE(
  NULLIF(trim(COALESCE(u.raw_user_meta_data->>'full_name', '')), ''),
  NULLIF(trim(COALESCE(u.raw_user_meta_data->>'name', '')), ''),
  NULLIF(trim(COALESCE(u.raw_user_meta_data->>'display_name', '')), ''),
  CASE
    WHEN NULLIF(trim(COALESCE(p.username, '')), '') IS NOT NULL
         AND lower(trim(p.username)) NOT IN ('user', 'anonymous', 'banterlore member', 'banterlore_member', 'member', 'creator', 'guest')
    THEN p.username
    ELSE NULL
  END,
  NULLIF(split_part(COALESCE(u.email, ''), '@', 1), '')
)
FROM auth.users u
WHERE u.id = p.user_id
  AND (
    NULLIF(trim(COALESCE(p.display_name, '')), '') IS NULL
    OR lower(trim(p.display_name)) IN (
      'user', 'users', 'anonymous', 'someone', 'null', 'undefined',
      'banterlore member', 'banterlore_member', 'banterlore user', 'banterlore_user',
      'banterlore creator', 'banterlore_creator', 'live creator', 'member', 'creator', 'guest', 'unknown'
    )
  );

-- Also make sure real named accounts are discoverable (not hidden by is_public = false)
UPDATE public.profiles p
SET is_public = true
WHERE COALESCE(p.is_public, false) = false
  AND (
    (
      NULLIF(trim(COALESCE(p.display_name, '')), '') IS NOT NULL
      AND lower(trim(p.display_name)) NOT IN (
        'user', 'users', 'anonymous', 'someone', 'null', 'undefined',
        'banterlore member', 'banterlore_member', 'member', 'creator', 'guest', 'unknown'
      )
    )
    OR (
      NULLIF(trim(COALESCE(p.username, '')), '') IS NOT NULL
      AND lower(trim(p.username)) NOT IN (
        'user', 'anonymous', 'banterlore member', 'banterlore_member', 'member', 'creator', 'guest'
      )
    )
  );

-- 4. Update RLS SELECT policy on public.profiles so discovery works cleanly
ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "profiles_select_public_discovery" ON public.profiles;
CREATE POLICY "profiles_select_public_discovery"
  ON public.profiles
  FOR SELECT
  TO anon, authenticated
  USING (
    COALESCE(is_public, true) = true
    OR (
      NULLIF(trim(COALESCE(display_name, '')), '') IS NOT NULL
      AND lower(trim(display_name)) NOT IN ('user', 'anonymous', 'banterlore member', 'member')
    )
    OR (
      auth.uid() IS NOT NULL
      AND (user_id::text = auth.uid()::text OR public.is_platform_admin())
    )
  );

-- 5. Re-grant column-level SELECT on all safe non-PII columns (including is_artist)
DO $$
DECLARE
  v_safe_cols text;
  v_view_cols text;
BEGIN
  SELECT string_agg(quote_ident(c.column_name), ', ' ORDER BY c.ordinal_position)
  INTO v_safe_cols
  FROM information_schema.columns c
  WHERE c.table_schema = 'public'
    AND c.table_name = 'profiles'
    AND c.column_name NOT IN (
      'phone_number', 'email', 'password', 'password_hash',
      'payout_account', 'mpesa_phone', 'bank_account', 'device_token',
      'fcm_token', 'last_ip', 'ip_address'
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
      'is_verified', 'is_artist', 'niche', 'primary_domain', 'selected_domains',
      'specializations', 'apple_music_artist_id', 'youtube_channel_id',
      'pinned_content_id', 'pinned_content_type', 'show_email', 'show_phone',
      'show_subscribers_list', 'show_reposts', 'show_favorites', 'show_liked',
      'show_tagged', 'posts_count', 'created_at', 'updated_at'
    );

  IF v_view_cols IS NOT NULL THEN
    EXECUTE 'DROP VIEW IF EXISTS public.public_profiles CASCADE';
    EXECUTE format(
      'CREATE OR REPLACE VIEW public.public_profiles WITH (security_invoker = true) AS SELECT %s FROM public.profiles p WHERE COALESCE(p.is_public, true) = true OR (auth.uid() IS NOT NULL AND (p.user_id::text = auth.uid()::text OR public.is_platform_admin()))',
      v_view_cols
    );
    REVOKE ALL ON TABLE public.public_profiles FROM PUBLIC;
    GRANT SELECT ON TABLE public.public_profiles TO anon, authenticated, service_role;
  END IF;
END $$;

-- 6. Rebuild get_public_profile(_user_id uuid) RPC with is_artist included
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
  is_artist boolean,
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
    COALESCE(p.is_public, true) AS is_public,
    (
      COALESCE(p.is_verified, false)
      OR NULLIF(trim(COALESCE(p.apple_music_artist_id, '')), '') IS NOT NULL
      OR EXISTS (
        SELECT 1 FROM public.verification_badges vb
        WHERE vb.user_id IN (p.user_id, p.id) AND COALESCE(vb.meets_criteria, true) = true
      )
    ) AS is_verified,
    COALESCE(p.is_artist, false) AS is_artist,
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
    p.created_at
  FROM public.profiles p
  WHERE (p.user_id = _user_id OR p.id = _user_id)
  LIMIT 1;
END;
$$;

REVOKE ALL ON FUNCTION public.get_public_profile(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_public_profile(uuid) TO anon, authenticated, service_role;

-- 7. Reload PostgREST schema cache so API sees the new column immediately
NOTIFY pgrst, 'reload schema';

COMMIT;
