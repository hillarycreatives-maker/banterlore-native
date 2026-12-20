-- ============================================================================
-- Fix song likes, comments, and reposts (schema + RLS policies).
-- Safe & idempotent: can be run in Supabase SQL Editor anytime.
--
-- Covers all three interactions on posted_songs:
--   1. public.reactions  -> nullable post_id so song likes & repost fallbacks save
--   2. public.comments   -> song_id column, nullable post_id, and RLS target helpers
--                           updated to check song_id (prevents comments_post_id_fkey
--                           and RLS denials on song comments/replies)
--   3. public.reposts    -> song_id column, nullable post_id, and RLS policies
--                           updated to check can_view_song(song_id::text)
-- ============================================================================

DO $$
BEGIN
  -- 1. REACTIONS (song likes & repost reaction fallback)
  IF to_regclass('public.reactions') IS NOT NULL THEN
    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'reactions' AND column_name = 'post_id'
    ) THEN
      ALTER TABLE public.reactions ALTER COLUMN post_id DROP NOT NULL;
    END IF;

    ALTER TABLE public.reactions ADD COLUMN IF NOT EXISTS content_id uuid;
    ALTER TABLE public.reactions ADD COLUMN IF NOT EXISTS content_type text DEFAULT 'post';
    ALTER TABLE public.reactions ADD COLUMN IF NOT EXISTS reaction_type text DEFAULT 'love';
  END IF;

  -- 2. COMMENTS (song comments & replies)
  IF to_regclass('public.comments') IS NOT NULL THEN
    ALTER TABLE public.comments ADD COLUMN IF NOT EXISTS song_id uuid;
    ALTER TABLE public.comments ADD COLUMN IF NOT EXISTS media_id uuid;
    ALTER TABLE public.comments ADD COLUMN IF NOT EXISTS story_id uuid;

    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'comments' AND column_name = 'post_id'
    ) THEN
      ALTER TABLE public.comments ALTER COLUMN post_id DROP NOT NULL;
    END IF;

    CREATE INDEX IF NOT EXISTS idx_comments_song_id
      ON public.comments (song_id) WHERE song_id IS NOT NULL;
    CREATE INDEX IF NOT EXISTS idx_comments_media_id
      ON public.comments (media_id) WHERE media_id IS NOT NULL;
  END IF;

  -- 3. REPOSTS (song reposts directly in public.reposts)
  IF to_regclass('public.reposts') IS NOT NULL THEN
    ALTER TABLE public.reposts ADD COLUMN IF NOT EXISTS song_id uuid;

    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'reposts' AND column_name = 'post_id'
    ) THEN
      ALTER TABLE public.reposts ALTER COLUMN post_id DROP NOT NULL;
    END IF;

    CREATE INDEX IF NOT EXISTS idx_reposts_song_id
      ON public.reposts (song_id) WHERE song_id IS NOT NULL;

    -- Refresh reposts RLS policies so song_id passes visibility checks
    DROP POLICY IF EXISTS "reposts_select_anon" ON public.reposts;
    CREATE POLICY "reposts_select_anon"
      ON public.reposts
      FOR SELECT
      TO anon
      USING (
        (post_id IS NOT NULL AND public.can_view_post(post_id::text))
        OR (song_id IS NOT NULL AND public.can_view_song(song_id::text))
      );

    DROP POLICY IF EXISTS "reposts_select_visible" ON public.reposts;
    CREATE POLICY "reposts_select_visible"
      ON public.reposts
      FOR SELECT
      TO authenticated
      USING (
        (post_id IS NOT NULL AND public.can_view_post(post_id::text))
        OR (song_id IS NOT NULL AND public.can_view_song(song_id::text))
        OR public.is_moderator_user()
      );

    DROP POLICY IF EXISTS "reposts_insert_own" ON public.reposts;
    CREATE POLICY "reposts_insert_own"
      ON public.reposts
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND (
          (post_id IS NOT NULL AND public.can_view_post(post_id::text))
          OR (song_id IS NOT NULL AND public.can_view_song(song_id::text))
        )
      );
  END IF;
END $$;

-- 4. Update comment RLS helper functions so song_id is recognized
CREATE OR REPLACE FUNCTION public.can_view_comment_target(p_comment jsonb)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_story_id text;
  v_song_id text;
  v_target_id text;
BEGIN
  IF p_comment IS NULL THEN
    RETURN false;
  END IF;

  v_story_id := NULLIF(trim(p_comment->>'story_id'), '');
  IF v_story_id IS NOT NULL THEN
    RETURN public.can_view_story(v_story_id);
  END IF;

  v_song_id := NULLIF(trim(p_comment->>'song_id'), '');
  IF v_song_id IS NOT NULL THEN
    RETURN public.can_view_song(v_song_id);
  END IF;

  v_target_id := COALESCE(
    NULLIF(trim(p_comment->>'post_id'), ''),
    NULLIF(trim(p_comment->>'media_id'), '')
  );

  IF v_target_id IS NOT NULL THEN
    IF public.can_view_post(v_target_id) THEN
      RETURN true;
    END IF;
    IF public.can_view_song(v_target_id) THEN
      RETURN true;
    END IF;
    IF public.can_view_chapter(v_target_id) THEN
      RETURN true;
    END IF;
    IF public.can_view_story(v_target_id) THEN
      RETURN true;
    END IF;
  END IF;

  RETURN false;
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_comment_target(jsonb) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_comment_target(jsonb) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.is_comment_target_owner(p_comment jsonb)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_target_id text;
  v_story_id text;
  v_owner text;
BEGIN
  IF auth.uid() IS NULL OR p_comment IS NULL THEN
    RETURN false;
  END IF;

  v_story_id := NULLIF(trim(p_comment->>'story_id'), '');
  IF v_story_id IS NOT NULL THEN
    RETURN public.is_story_owner(v_story_id);
  END IF;

  v_target_id := COALESCE(
    NULLIF(trim(p_comment->>'song_id'), ''),
    NULLIF(trim(p_comment->>'post_id'), ''),
    NULLIF(trim(p_comment->>'media_id'), '')
  );
  IF v_target_id IS NULL THEN
    RETURN false;
  END IF;

  IF to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT up.user_id::text INTO v_owner FROM public.user_posts up WHERE up.id::text = v_target_id LIMIT 1;
    IF v_owner IS NOT NULL THEN
      RETURN public.is_banterlore_owner(v_owner);
    END IF;
  END IF;

  IF to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT ps.user_id::text INTO v_owner FROM public.posted_songs ps WHERE ps.id::text = v_target_id LIMIT 1;
    IF v_owner IS NOT NULL THEN
      RETURN public.is_banterlore_owner(v_owner);
    END IF;
  END IF;

  RETURN false;
END;
$$;

REVOKE ALL ON FUNCTION public.is_comment_target_owner(jsonb) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_comment_target_owner(jsonb) TO authenticated, service_role;

-- Refresh PostgREST schema cache immediately
NOTIFY pgrst, 'reload schema';
