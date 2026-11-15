-- ============================================================================
-- BANTERLORE: SECOND SECURITY AUDIT & PRODUCTION RLS MIGRATION
-- ============================================================================
-- Audit Corrections Applied:
--   1. SECURITY DEFINER Trigger Bypass Fixed:
--      enforce_dm_update_rules(), enforce_user_notification_update_rules(),
--      and enforce_profile_update_rules() are now SECURITY INVOKER and NEVER
--      use current_user for privilege checks.
--   2. Comment Privacy Separated from Comment Authorship:
--      can_view_comment_target() checks ONLY underlying target visibility
--      (no early return for comment author), gating both SELECT and INSERT.
--   3. Profile PII Privacy Enforced:
--      Table-level SELECT revoked on public.profiles; column-level SELECT
--      granted ONLY on non-PII discovery columns; public.public_profiles view
--      created; own private fields served via get_own_phone_number(),
--      get_own_date_of_birth(), get_own_private_profile(); contact discovery
--      moved to match_phone_contacts(text[]).
--   4. Role Separation Implemented:
--      Separate helpers for super_admin, platform admin (admin/super_admin),
--      moderators, customer support/community, and content editors.
--      Private DMs and chat attachments are strictly participant-only.
--   5. Storage Security Hardened:
--      Canonical public.chat_attachments mapping table replaces fragile
--      substring matching; all existing policies on storage.objects
--      referencing 'chat-attachments' are dropped dynamically and replaced
--      with owner = auth.uid() + canonical participant policies.
--   6. Legacy Privilege Escalation Patched:
--      Revokes anon/authenticated EXECUTE on public.purge_all_posts() and
--      public.apply_verified_identity(...); secures 20261111 invite RPCs;
--      explicit GRANT/REVOKE and RLS across all 18 tables.
--   7. Cloudflare R2 Feed Pipeline Untouched:
--      Does NOT modify r2-storage or media-uploads feed/video/CDN pipeline.
-- ============================================================================

BEGIN;

-- ============================================================================
-- 0. EXTENSIONS & CLEANUP OF LEGACY OVERLOADS
-- ============================================================================
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Drop old (uuid) overloads so text-parameterized helpers are unambiguous
-- regardless of whether underlying ID columns are uuid or text.
DROP FUNCTION IF EXISTS public.can_view_post(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.is_story_owner(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.can_view_story(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.is_dm_participant(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.can_view_song(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.can_view_chapter(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.can_view_reaction_target(text, uuid) CASCADE;
DROP FUNCTION IF EXISTS public.is_group_member(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.is_group_admin(uuid) CASCADE;
DROP FUNCTION IF EXISTS public.can_view_comment_row(jsonb) CASCADE;

-- ============================================================================
-- 1. CORE IDENTITY, TRUSTED CONTEXT & ROLE SEPARATION HELPERS
-- ============================================================================

-- Trusted execution context check for SECURITY INVOKER triggers.
-- Never checks current_user inside SECURITY DEFINER!
CREATE OR REPLACE FUNCTION public.is_trusted_db_bypass()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
  SELECT
    COALESCE(NULLIF(current_setting('request.jwt.claim.role', true), ''), auth.role()) = 'service_role'
    OR (
      auth.uid() IS NULL
      AND NULLIF(current_setting('request.jwt.claims', true), '') IS NULL
      AND session_user IN ('postgres', 'supabase_admin')
    );
$$;

REVOKE ALL ON FUNCTION public.is_trusted_db_bypass() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.is_trusted_db_bypass() TO anon, authenticated, service_role;

-- Matches either auth.uid()::text OR a profiles.id::text belonging to auth.uid()
CREATE OR REPLACE FUNCTION public.is_banterlore_owner(target_id text)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT
    auth.uid() IS NOT NULL
    AND target_id IS NOT NULL
    AND (
      target_id = auth.uid()::text
      OR EXISTS (
        SELECT 1
        FROM public.profiles p
        WHERE p.id::text = target_id
          AND p.user_id::text = auth.uid()::text
      )
    );
$$;

REVOKE ALL ON FUNCTION public.is_banterlore_owner(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_banterlore_owner(text) TO authenticated, service_role;

-- Matches another user's identifier (auth UUID or profiles.id) across both representations
CREATE OR REPLACE FUNCTION public.same_banterlore_user(id_a text, id_b text)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT
    id_a IS NOT NULL
    AND id_b IS NOT NULL
    AND (
      id_a = id_b
      OR EXISTS (
        SELECT 1
        FROM public.profiles p
        WHERE (p.id::text = id_a OR p.user_id::text = id_a)
          AND (p.id::text = id_b OR p.user_id::text = id_b)
      )
    );
$$;

REVOKE ALL ON FUNCTION public.same_banterlore_user(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.same_banterlore_user(text, text) TO anon, authenticated, service_role;

-- Generic role lookup helper
CREATE OR REPLACE FUNCTION public.has_banterlore_role(p_roles text[])
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_has boolean := false;
BEGIN
  IF auth.uid() IS NULL OR p_roles IS NULL OR array_length(p_roles, 1) IS NULL THEN
    RETURN false;
  END IF;

  IF to_regclass('public.user_roles') IS NULL THEN
    RETURN false;
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.user_roles ur
    WHERE public.is_banterlore_owner(ur.user_id::text)
      AND lower(ur.role::text) = ANY (p_roles)
  ) INTO v_has;

  RETURN COALESCE(v_has, false);
END;
$$;

REVOKE ALL ON FUNCTION public.has_banterlore_role(text[]) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.has_banterlore_role(text[]) TO authenticated, service_role;

-- 1a. Super Administrator ONLY
CREATE OR REPLACE FUNCTION public.is_super_admin()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT public.has_banterlore_role(ARRAY['super_admin']);
$$;

REVOKE ALL ON FUNCTION public.is_super_admin() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_super_admin() TO authenticated, service_role;

-- 1b. Platform Administrators ONLY (does NOT include moderators, support, or editors)
CREATE OR REPLACE FUNCTION public.is_platform_admin()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT public.has_banterlore_role(ARRAY['admin', 'super_admin']);
$$;

REVOKE ALL ON FUNCTION public.is_platform_admin() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_platform_admin() TO authenticated, service_role;

-- Backwards-compatible alias constrained strictly to platform admins
CREATE OR REPLACE FUNCTION public.is_admin_user()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT public.is_platform_admin();
$$;

REVOKE ALL ON FUNCTION public.is_admin_user() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_admin_user() TO authenticated, service_role;

-- 1c. Moderators (reports, burns, flagged posts/comments/stories — NO DM or role-grant access)
CREATE OR REPLACE FUNCTION public.is_moderator_user()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT public.has_banterlore_role(ARRAY[
    'admin', 'super_admin',
    'moderator', 'moderation_admin',
    'reports_reviewer', 'content_moderator', 'user_moderator'
  ]);
$$;

REVOKE ALL ON FUNCTION public.is_moderator_user() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_moderator_user() TO authenticated, service_role;

-- 1d. Customer Support & Community Operations (support chat/tickets — NO DM/profile-delete/role-grant)
CREATE OR REPLACE FUNCTION public.is_support_user()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT public.has_banterlore_role(ARRAY[
    'admin', 'super_admin',
    'chat_support', 'user_liaison', 'community_admin', 'engagement_manager'
  ]);
$$;

REVOKE ALL ON FUNCTION public.is_support_user() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_support_user() TO authenticated, service_role;

-- 1e. Content Editors (stories/comics/characters editorial workflow ONLY)
CREATE OR REPLACE FUNCTION public.is_editor_user()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT public.has_banterlore_role(ARRAY[
    'admin', 'super_admin',
    'content_admin', 'stories_editor', 'comics_editor', 'characters_editor'
  ]);
$$;

REVOKE ALL ON FUNCTION public.is_editor_user() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_editor_user() TO authenticated, service_role;

-- ============================================================================
-- 2. BLOCK / FOLLOW / CONTENT VISIBILITY HELPERS (TEXT-SAFE)
-- ============================================================================

CREATE OR REPLACE FUNCTION public.is_blocked_between_caller(p_other_user_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_blocked boolean := false;
BEGIN
  IF auth.uid() IS NULL OR p_other_user_id IS NULL THEN
    RETURN false;
  END IF;

  IF to_regclass('public.blocked_users') IS NULL THEN
    RETURN false;
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.blocked_users b
    WHERE (
      public.is_banterlore_owner(b.blocker_id::text)
      AND public.same_banterlore_user(b.blocked_id::text, p_other_user_id)
    )
    OR (
      public.is_banterlore_owner(b.blocked_id::text)
      AND public.same_banterlore_user(b.blocker_id::text, p_other_user_id)
    )
  ) INTO v_blocked;

  RETURN COALESCE(v_blocked, false);
END;
$$;

REVOKE ALL ON FUNCTION public.is_blocked_between_caller(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.is_blocked_between_caller(text) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.is_following_user(p_target_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_follows boolean := false;
BEGIN
  IF auth.uid() IS NULL OR p_target_id IS NULL THEN
    RETURN false;
  END IF;

  IF to_regclass('public.follows') IS NULL THEN
    RETURN false;
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.follows f
    WHERE public.is_banterlore_owner(f.follower_id::text)
      AND public.same_banterlore_user(f.following_id::text, p_target_id)
  ) INTO v_follows;

  RETURN COALESCE(v_follows, false);
END;
$$;

REVOKE ALL ON FUNCTION public.is_following_user(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_following_user(text) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.is_followed_by_user(p_target_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_followed boolean := false;
BEGIN
  IF auth.uid() IS NULL OR p_target_id IS NULL THEN
    RETURN false;
  END IF;

  IF to_regclass('public.follows') IS NULL THEN
    RETURN false;
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.follows f
    WHERE public.same_banterlore_user(f.follower_id::text, p_target_id)
      AND public.is_banterlore_owner(f.following_id::text)
  ) INTO v_followed;

  RETURN COALESCE(v_followed, false);
END;
$$;

REVOKE ALL ON FUNCTION public.is_followed_by_user(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_followed_by_user(text) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.can_view_profile_content(p_user_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_is_public boolean;
BEGIN
  IF p_user_id IS NULL THEN
    RETURN false;
  END IF;

  IF auth.uid() IS NOT NULL AND (public.is_banterlore_owner(p_user_id) OR public.is_platform_admin()) THEN
    RETURN true;
  END IF;

  IF auth.uid() IS NOT NULL AND public.is_blocked_between_caller(p_user_id) THEN
    RETURN false;
  END IF;

  IF to_regclass('public.profiles') IS NULL THEN
    RETURN true;
  END IF;

  SELECT COALESCE(p.is_public, true)
  INTO v_is_public
  FROM public.profiles p
  WHERE p.user_id::text = p_user_id OR p.id::text = p_user_id
  LIMIT 1;

  IF v_is_public IS NULL OR v_is_public = true THEN
    RETURN true;
  END IF;

  RETURN auth.uid() IS NOT NULL AND public.is_following_user(p_user_id);
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_profile_content(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_profile_content(text) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.can_view_post(p_post_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_user_id text;
  v_mod_status text;
BEGIN
  IF p_post_id IS NULL OR NULLIF(trim(p_post_id), '') IS NULL OR to_regclass('public.user_posts') IS NULL THEN
    RETURN false;
  END IF;

  SELECT up.user_id::text, COALESCE(up.moderation_status, 'approved')
  INTO v_user_id, v_mod_status
  FROM public.user_posts up
  WHERE up.id::text = p_post_id
  LIMIT 1;

  IF NOT FOUND THEN
    RETURN false;
  END IF;

  IF auth.uid() IS NOT NULL AND (public.is_banterlore_owner(v_user_id) OR public.is_platform_admin()) THEN
    RETURN true;
  END IF;

  IF v_mod_status <> 'approved' THEN
    RETURN false;
  END IF;

  RETURN public.can_view_profile_content(v_user_id);
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_post(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_post(text) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.is_story_owner(p_story_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_rec jsonb;
  v_author text;
  v_sub text;
BEGIN
  IF auth.uid() IS NULL OR p_story_id IS NULL OR NULLIF(trim(p_story_id), '') IS NULL OR to_regclass('public.stories') IS NULL THEN
    RETURN false;
  END IF;

  SELECT to_jsonb(s)
  INTO v_rec
  FROM public.stories s
  WHERE s.id::text = p_story_id
  LIMIT 1;

  IF v_rec IS NULL THEN
    RETURN false;
  END IF;

  v_author := NULLIF(v_rec->>'author_id', '');
  v_sub := NULLIF(v_rec->>'submitted_by', '');

  RETURN (v_author IS NOT NULL AND public.is_banterlore_owner(v_author))
      OR (v_sub IS NOT NULL AND public.is_banterlore_owner(v_sub));
END;
$$;

REVOKE ALL ON FUNCTION public.is_story_owner(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_story_owner(text) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.can_view_story(p_story_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_rec jsonb;
  v_owner text;
  v_is_published boolean;
  v_status text;
  v_desc jsonb;
  v_tag text;
  v_audience text;
  v_allow_list jsonb;
BEGIN
  IF p_story_id IS NULL OR NULLIF(trim(p_story_id), '') IS NULL OR to_regclass('public.stories') IS NULL THEN
    RETURN false;
  END IF;

  SELECT to_jsonb(s)
  INTO v_rec
  FROM public.stories s
  WHERE s.id::text = p_story_id
  LIMIT 1;

  IF v_rec IS NULL THEN
    RETURN false;
  END IF;

  v_owner := COALESCE(NULLIF(v_rec->>'author_id', ''), NULLIF(v_rec->>'submitted_by', ''));
  v_is_published := COALESCE((v_rec->>'is_published')::boolean, false);
  v_status := v_rec->>'status';

  IF auth.uid() IS NOT NULL AND (
    (NULLIF(v_rec->>'author_id', '') IS NOT NULL AND public.is_banterlore_owner(v_rec->>'author_id'))
    OR (NULLIF(v_rec->>'submitted_by', '') IS NOT NULL AND public.is_banterlore_owner(v_rec->>'submitted_by'))
    OR public.is_platform_admin()
  ) THEN
    RETURN true;
  END IF;

  IF NOT v_is_published THEN
    RETURN false;
  END IF;

  IF NULLIF(v_rec->>'submitted_by', '') IS NOT NULL AND v_status IS NOT NULL AND v_status <> 'approved' THEN
    RETURN false;
  END IF;

  BEGIN
    v_desc := (v_rec->>'description')::jsonb;
  EXCEPTION WHEN OTHERS THEN
    v_desc := NULL;
  END;

  IF v_desc IS NOT NULL THEN
    v_tag := v_desc->>'tag';
    v_audience := LOWER(COALESCE(v_desc->>'audience', 'everyone'));
    IF v_tag = 'status_24h' AND v_owner IS NOT NULL THEN
      IF auth.uid() IS NOT NULL AND public.is_blocked_between_caller(v_owner) THEN
        RETURN false;
      END IF;
      IF v_audience IN ('everyone', 'public', '') THEN
        RETURN public.can_view_profile_content(v_owner);
      ELSIF v_audience = 'followers' THEN
        RETURN auth.uid() IS NOT NULL AND public.is_following_user(v_owner);
      ELSIF v_audience = 'following' THEN
        RETURN auth.uid() IS NOT NULL AND public.is_followed_by_user(v_owner);
      ELSIF v_audience = 'friends' THEN
        RETURN auth.uid() IS NOT NULL AND public.is_following_user(v_owner) AND public.is_followed_by_user(v_owner);
      ELSIF v_audience = 'no_one_except' THEN
        v_allow_list := v_desc->'allowedUserIds';
        IF auth.uid() IS NOT NULL AND v_allow_list IS NOT NULL AND jsonb_typeof(v_allow_list) = 'array' THEN
          RETURN EXISTS (
            SELECT 1
            FROM jsonb_array_elements_text(v_allow_list) AS a(uid)
            WHERE public.is_banterlore_owner(a.uid)
          );
        END IF;
        RETURN false;
      ELSE
        RETURN public.can_view_profile_content(v_owner);
      END IF;
    END IF;
  END IF;

  IF v_owner IS NOT NULL THEN
    RETURN public.can_view_profile_content(v_owner);
  END IF;

  RETURN true;
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_story(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_story(text) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.is_dm_participant(p_message_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_ok boolean := false;
BEGIN
  IF auth.uid() IS NULL OR p_message_id IS NULL OR NULLIF(trim(p_message_id), '') IS NULL OR to_regclass('public.direct_messages') IS NULL THEN
    RETURN false;
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.direct_messages dm
    WHERE dm.id::text = p_message_id
      AND (
        public.is_banterlore_owner(dm.sender_id::text)
        OR public.is_banterlore_owner(dm.receiver_id::text)
      )
  ) INTO v_ok;

  RETURN COALESCE(v_ok, false);
END;
$$;

REVOKE ALL ON FUNCTION public.is_dm_participant(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_dm_participant(text) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.can_view_song(p_song_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_rec jsonb;
  v_user_id text;
  v_active boolean;
  v_status text;
BEGIN
  IF p_song_id IS NULL OR NULLIF(trim(p_song_id), '') IS NULL OR to_regclass('public.posted_songs') IS NULL THEN
    RETURN false;
  END IF;

  SELECT to_jsonb(ps) INTO v_rec FROM public.posted_songs ps WHERE ps.id::text = p_song_id LIMIT 1;
  IF v_rec IS NULL THEN
    RETURN false;
  END IF;

  v_user_id := v_rec->>'user_id';
  IF auth.uid() IS NOT NULL AND (public.is_banterlore_owner(v_user_id) OR public.is_platform_admin()) THEN
    RETURN true;
  END IF;

  IF v_user_id IS NOT NULL AND auth.uid() IS NOT NULL AND public.is_blocked_between_caller(v_user_id) THEN
    RETURN false;
  END IF;

  v_active := COALESCE((v_rec->>'is_active')::boolean, true);
  v_status := COALESCE(v_rec->>'moderation_status', 'approved');
  RETURN v_active AND v_status = 'approved';
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_song(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_song(text) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.can_view_chapter(p_chapter_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_story_id text;
BEGIN
  IF p_chapter_id IS NULL OR NULLIF(trim(p_chapter_id), '') IS NULL OR to_regclass('public.chapters') IS NULL THEN
    RETURN false;
  END IF;

  SELECT c.story_id::text INTO v_story_id FROM public.chapters c WHERE c.id::text = p_chapter_id LIMIT 1;
  IF NOT FOUND THEN
    RETURN false;
  END IF;

  IF v_story_id IS NULL THEN
    RETURN true;
  END IF;

  RETURN public.can_view_story(v_story_id);
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_chapter(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_chapter(text) TO anon, authenticated, service_role;

-- AUDIT FIX #2: Pure target visibility check (DOES NOT check comment.user_id).
-- Both comment SELECT and INSERT enforce this independently of comment authorship.
CREATE OR REPLACE FUNCTION public.can_view_comment_target(p_comment jsonb)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_story_id text;
  v_target_id text;
BEGIN
  IF p_comment IS NULL THEN
    RETURN false;
  END IF;

  v_story_id := NULLIF(trim(p_comment->>'story_id'), '');
  v_target_id := COALESCE(
    NULLIF(trim(p_comment->>'post_id'), ''),
    NULLIF(trim(p_comment->>'media_id'), '')
  );

  IF v_story_id IS NOT NULL THEN
    RETURN public.can_view_story(v_story_id);
  END IF;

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

CREATE OR REPLACE FUNCTION public.can_view_reaction_target(p_content_type text, p_content_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_type text := LOWER(COALESCE(p_content_type, ''));
  v_comment jsonb;
BEGIN
  IF p_content_id IS NULL OR NULLIF(trim(p_content_id), '') IS NULL THEN
    RETURN false;
  END IF;

  IF v_type = 'direct_message' THEN
    RETURN public.is_dm_participant(p_content_id);
  ELSIF v_type = 'post' THEN
    RETURN public.can_view_post(p_content_id);
  ELSIF v_type IN ('story', 'comic') THEN
    RETURN public.can_view_story(p_content_id);
  ELSIF v_type = 'song' THEN
    RETURN public.can_view_song(p_content_id);
  ELSIF v_type = 'chapter' THEN
    RETURN public.can_view_chapter(p_content_id);
  ELSIF v_type = 'comment' THEN
    IF to_regclass('public.comments') IS NULL THEN
      RETURN false;
    END IF;
    SELECT to_jsonb(c) INTO v_comment FROM public.comments c WHERE c.id::text = p_content_id LIMIT 1;
    RETURN public.can_view_comment_target(v_comment);
  ELSE
    RETURN false;
  END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.can_view_reaction_target(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_reaction_target(text, text) TO anon, authenticated, service_role;


-- ============================================================================
-- 3. GROUPS & GROUP MEMBERS (Schema-safe CREATE + ALTER + Strict RLS)
-- ============================================================================
CREATE TABLE IF NOT EXISTS public.groups (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  name TEXT NOT NULL CHECK (char_length(trim(name)) BETWEEN 1 AND 120),
  description TEXT,
  avatar_url TEXT,
  created_by UUID NOT NULL,
  is_public BOOLEAN NOT NULL DEFAULT false,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Never assume CREATE TABLE IF NOT EXISTS repaired an existing table
ALTER TABLE public.groups
  ADD COLUMN IF NOT EXISTS description TEXT,
  ADD COLUMN IF NOT EXISTS avatar_url TEXT,
  ADD COLUMN IF NOT EXISTS is_public BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

CREATE TABLE IF NOT EXISTS public.group_members (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  group_id UUID NOT NULL REFERENCES public.groups(id) ON DELETE CASCADE,
  user_id UUID NOT NULL,
  role TEXT NOT NULL DEFAULT 'member' CHECK (role IN ('admin', 'moderator', 'approver', 'member')),
  is_admin BOOLEAN NOT NULL DEFAULT false,
  joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (group_id, user_id)
);

ALTER TABLE public.group_members
  ADD COLUMN IF NOT EXISTS role TEXT NOT NULL DEFAULT 'member',
  ADD COLUMN IF NOT EXISTS is_admin BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT now();

CREATE INDEX IF NOT EXISTS idx_groups_created_by ON public.groups (created_by);
CREATE INDEX IF NOT EXISTS idx_groups_created_at_desc ON public.groups (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_group_members_group_id ON public.group_members (group_id);
CREATE INDEX IF NOT EXISTS idx_group_members_user_id ON public.group_members (user_id);

-- SECURITY INVOKER: purely normalizes row columns
CREATE OR REPLACE FUNCTION public.sync_group_member_flags()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF NEW.role IS NULL OR trim(NEW.role) = '' THEN
    NEW.role := CASE WHEN COALESCE(NEW.is_admin, false) THEN 'admin' ELSE 'member' END;
  END IF;
  NEW.is_admin := (NEW.role = 'admin');
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_sync_group_member_flags ON public.group_members;
CREATE TRIGGER trg_sync_group_member_flags
  BEFORE INSERT OR UPDATE ON public.group_members
  FOR EACH ROW
  EXECUTE FUNCTION public.sync_group_member_flags();

CREATE OR REPLACE FUNCTION public.is_group_member(p_group_id text)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT auth.uid() IS NOT NULL AND p_group_id IS NOT NULL AND (
    EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id::text = p_group_id
        AND public.is_banterlore_owner(gm.user_id::text)
    )
    OR EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id::text = p_group_id
        AND public.is_banterlore_owner(g.created_by::text)
    )
  );
$$;

REVOKE ALL ON FUNCTION public.is_group_member(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_group_member(text) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.is_group_admin(p_group_id text)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT auth.uid() IS NOT NULL AND p_group_id IS NOT NULL AND (
    EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id::text = p_group_id
        AND public.is_banterlore_owner(g.created_by::text)
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id::text = p_group_id
        AND public.is_banterlore_owner(gm.user_id::text)
        AND (gm.role = 'admin' OR gm.is_admin = true)
    )
  );
$$;

REVOKE ALL ON FUNCTION public.is_group_admin(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_group_admin(text) TO authenticated, service_role;

REVOKE ALL ON TABLE public.groups FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.groups TO authenticated;

REVOKE ALL ON TABLE public.group_members FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.group_members TO authenticated;

DO $$
DECLARE pol record;
BEGIN
  ALTER TABLE public.groups ENABLE ROW LEVEL SECURITY;
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'groups'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.groups', pol.policyname);
  END LOOP;

  CREATE POLICY "groups_select_member_or_public"
    ON public.groups
    FOR SELECT
    TO authenticated
    USING (
      public.is_banterlore_owner(created_by::text)
      OR public.is_group_member(id::text)
      OR COALESCE(is_public, false) = true
      OR public.is_platform_admin()
    );

  CREATE POLICY "groups_insert_creator"
    ON public.groups
    FOR INSERT
    TO authenticated
    WITH CHECK (
      public.is_banterlore_owner(created_by::text)
    );

  CREATE POLICY "groups_update_admin"
    ON public.groups
    FOR UPDATE
    TO authenticated
    USING (public.is_group_admin(id::text) OR public.is_platform_admin())
    WITH CHECK (public.is_group_admin(id::text) OR public.is_platform_admin());

  CREATE POLICY "groups_delete_creator"
    ON public.groups
    FOR DELETE
    TO authenticated
    USING (public.is_banterlore_owner(created_by::text) OR public.is_platform_admin());

  ALTER TABLE public.group_members ENABLE ROW LEVEL SECURITY;
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'group_members'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.group_members', pol.policyname);
  END LOOP;

  CREATE POLICY "group_members_select_members"
    ON public.group_members
    FOR SELECT
    TO authenticated
    USING (
      public.is_banterlore_owner(user_id::text)
      OR public.is_group_member(group_id::text)
      OR public.is_platform_admin()
    );

  CREATE POLICY "group_members_insert_authorized"
    ON public.group_members
    FOR INSERT
    TO authenticated
    WITH CHECK (
      public.is_group_admin(group_id::text)
      OR (
        public.is_banterlore_owner(user_id::text)
        AND role = 'member'
        AND COALESCE(is_admin, false) = false
        AND EXISTS (
          SELECT 1 FROM public.groups g WHERE g.id = group_id AND COALESCE(g.is_public, false) = true
        )
      )
      OR public.is_platform_admin()
    );

  CREATE POLICY "group_members_update_admin_only"
    ON public.group_members
    FOR UPDATE
    TO authenticated
    USING (public.is_group_admin(group_id::text) OR public.is_platform_admin())
    WITH CHECK (public.is_group_admin(group_id::text) OR public.is_platform_admin());

  CREATE POLICY "group_members_delete_admin_or_self"
    ON public.group_members
    FOR DELETE
    TO authenticated
    USING (
      public.is_group_admin(group_id::text)
      OR public.is_banterlore_owner(user_id::text)
      OR public.is_platform_admin()
    );
END $$;


-- ============================================================================
-- 4. DIRECT MESSAGES & CANONICAL CHAT ATTACHMENTS
-- ============================================================================
-- AUDIT FIX #1: Trigger is SECURITY INVOKER (NO SECURITY DEFINER bypass!).
-- AUDIT FIX #4: DMs are STRICTLY participant-only (even moderators/support
--               and non-participating admins cannot read private DMs).
-- ============================================================================

CREATE OR REPLACE FUNCTION public.enforce_dm_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_is_sender boolean;
  v_is_receiver boolean;
  v_old jsonb := to_jsonb(OLD);
  v_new jsonb := to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass() THEN
    RETURN NEW;
  END IF;

  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required to update direct messages' USING ERRCODE = '42501';
  END IF;

  IF (v_new->>'id') IS DISTINCT FROM (v_old->>'id')
     OR (v_new->>'sender_id') IS DISTINCT FROM (v_old->>'sender_id')
     OR (v_new->>'receiver_id') IS DISTINCT FROM (v_old->>'receiver_id')
     OR (v_new->>'created_at') IS DISTINCT FROM (v_old->>'created_at')
     OR (v_new->>'reply_to_id') IS DISTINCT FROM (v_old->>'reply_to_id') THEN
    RAISE EXCEPTION 'Direct message routing and identity fields are immutable' USING ERRCODE = '42501';
  END IF;

  v_is_sender := public.is_banterlore_owner(OLD.sender_id::text);
  v_is_receiver := public.is_banterlore_owner(OLD.receiver_id::text);

  IF NOT v_is_sender AND NOT v_is_receiver THEN
    RAISE EXCEPTION 'Not authorized to update this direct message' USING ERRCODE = '42501';
  END IF;

  IF NOT v_is_sender AND v_is_receiver THEN
    IF (v_new - ARRAY['is_read', 'reaction']) IS DISTINCT FROM (v_old - ARRAY['is_read', 'reaction']) THEN
      RAISE EXCEPTION 'Message recipients may only update read status or reactions' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
  END IF;

  IF (v_new - ARRAY[
    'message', 'edited_at', 'is_deleted', 'deleted_at',
    'media_url', 'attachment_path', 'media_type', 'file_name', 'reaction', 'is_read'
  ]) IS DISTINCT FROM (v_old - ARRAY[
    'message', 'edited_at', 'is_deleted', 'deleted_at',
    'media_url', 'attachment_path', 'media_type', 'file_name', 'reaction', 'is_read'
  ]) THEN
    RAISE EXCEPTION 'Disallowed column modification on direct message' USING ERRCODE = '42501';
  END IF;

  RETURN NEW;
END;
$$;

-- Canonical chat attachment path parser (handles Supabase Storage paths & CDN URLs cleanly)
CREATE OR REPLACE FUNCTION public.extract_chat_attachment_path(p_media_url text)
RETURNS text
LANGUAGE plpgsql
IMMUTABLE
SET search_path = public, pg_temp
AS $$
DECLARE
  v_clean text;
  v_m text[];
BEGIN
  IF p_media_url IS NULL OR NULLIF(trim(p_media_url), '') IS NULL THEN
    RETURN NULL;
  END IF;

  v_clean := split_part(trim(p_media_url), '?', 1);

  -- Match Supabase Storage or R2 URL containing /chat-attachments/<object_path>
  v_m := regexp_match(v_clean, '/chat-attachments/(.+)$');
  IF v_m IS NOT NULL AND NULLIF(v_m[1], '') IS NOT NULL THEN
    RETURN ltrim(v_m[1], '/');
  END IF;

  -- Direct bucket-relative path e.g. 'voice/{uid}-123.webm' or '{uid}/file.png'
  IF v_clean !~* '^https?://' AND v_clean !~* '^data:' AND v_clean LIKE '%/%' THEN
    RETURN ltrim(v_clean, '/');
  END IF;

  RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public.extract_chat_attachment_path(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.extract_chat_attachment_path(text) TO authenticated, service_role;

-- Canonical public.chat_attachments table (created cleanly matching direct_messages.id type)
DO $$
DECLARE
  v_dm_id_type text := 'uuid';
BEGIN
  IF to_regclass('public.chat_attachments') IS NULL THEN
    IF to_regclass('public.direct_messages') IS NOT NULL THEN
      SELECT format_type(a.atttypid, a.atttypmod)
      INTO v_dm_id_type
      FROM pg_attribute a
      WHERE a.attrelid = 'public.direct_messages'::regclass
        AND a.attname = 'id'
        AND NOT a.attisdropped
      LIMIT 1;
    END IF;

    IF to_regclass('public.direct_messages') IS NOT NULL AND v_dm_id_type IS NOT NULL THEN
      EXECUTE format(
        $sql$
        CREATE TABLE public.chat_attachments (
          id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
          bucket_id TEXT NOT NULL DEFAULT 'chat-attachments',
          object_path TEXT NOT NULL UNIQUE,
          message_id %s REFERENCES public.direct_messages(id) ON DELETE CASCADE,
          uploader_id TEXT NOT NULL,
          sender_id TEXT,
          receiver_id TEXT,
          media_type TEXT,
          file_name TEXT,
          created_at TIMESTAMPTZ NOT NULL DEFAULT now()
        )
        $sql$,
        v_dm_id_type
      );
    ELSE
      CREATE TABLE public.chat_attachments (
        id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
        bucket_id TEXT NOT NULL DEFAULT 'chat-attachments',
        object_path TEXT NOT NULL UNIQUE,
        message_id UUID,
        uploader_id TEXT NOT NULL,
        sender_id TEXT,
        receiver_id TEXT,
        media_type TEXT,
        file_name TEXT,
        created_at TIMESTAMPTZ NOT NULL DEFAULT now()
      );
    END IF;
  END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_chat_attachments_object_path ON public.chat_attachments (object_path);
CREATE INDEX IF NOT EXISTS idx_chat_attachments_message_id ON public.chat_attachments (message_id);
CREATE INDEX IF NOT EXISTS idx_chat_attachments_participants ON public.chat_attachments (sender_id, receiver_id);

-- Trigger to keep public.chat_attachments synchronized automatically whenever DMs attach media
CREATE OR REPLACE FUNCTION public.sync_dm_chat_attachment()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_path text;
  v_dm jsonb;
BEGIN
  IF to_regclass('public.chat_attachments') IS NULL THEN
    RETURN NEW;
  END IF;

  v_dm := to_jsonb(NEW);
  v_path := COALESCE(
    NULLIF(ltrim(trim(v_dm->>'attachment_path'), '/'), ''),
    public.extract_chat_attachment_path(NEW.media_url)
  );
  IF v_path IS NULL THEN
    RETURN NEW;
  END IF;
  INSERT INTO public.chat_attachments (
    bucket_id, object_path, message_id, uploader_id, sender_id, receiver_id, media_type, file_name
  )
  VALUES (
    'chat-attachments',
    v_path,
    NEW.id,
    NEW.sender_id::text,
    NEW.sender_id::text,
    NEW.receiver_id::text,
    v_dm->>'media_type',
    v_dm->>'file_name'
  )
  ON CONFLICT (object_path) DO UPDATE
    SET message_id = EXCLUDED.message_id,
        sender_id = EXCLUDED.sender_id,
        receiver_id = EXCLUDED.receiver_id,
        media_type = COALESCE(EXCLUDED.media_type, public.chat_attachments.media_type),
        file_name = COALESCE(EXCLUDED.file_name, public.chat_attachments.file_name);

  RETURN NEW;
END;
$$;

-- Canonical storage-policy helper (replaces fragile URL substring search)
CREATE OR REPLACE FUNCTION public.is_chat_attachment_participant(p_object_path text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_ok boolean := false;
BEGIN
  IF auth.uid() IS NULL OR p_object_path IS NULL OR NULLIF(trim(p_object_path), '') IS NULL THEN
    RETURN false;
  END IF;

  IF to_regclass('public.chat_attachments') IS NULL THEN
    RETURN false;
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.chat_attachments ca
    WHERE ca.bucket_id = 'chat-attachments'
      AND ca.object_path = ltrim(p_object_path, '/')
      AND (
        public.is_banterlore_owner(ca.uploader_id)
        OR public.is_banterlore_owner(ca.sender_id)
        OR public.is_banterlore_owner(ca.receiver_id)
      )
  ) INTO v_ok;

  RETURN COALESCE(v_ok, false);
END;
$$;

REVOKE ALL ON FUNCTION public.is_chat_attachment_participant(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_chat_attachment_participant(text) TO authenticated, service_role;

-- Direct messages + Chat attachments RLS & Backfill
DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.direct_messages') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.direct_messages FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.direct_messages TO authenticated;

    ALTER TABLE public.direct_messages ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'direct_messages'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.direct_messages', pol.policyname);
    END LOOP;

    -- Strictly participant-only (NO blanket moderator/support/admin read access)
    CREATE POLICY "dm_select_participants"
      ON public.direct_messages
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(sender_id::text)
        OR public.is_banterlore_owner(receiver_id::text)
      );

    CREATE POLICY "dm_insert_sender_only"
      ON public.direct_messages
      FOR INSERT
      TO authenticated
      WITH CHECK (
        sender_id IS NOT NULL
        AND receiver_id IS NOT NULL
        AND public.is_banterlore_owner(sender_id::text)
        AND NOT public.is_blocked_between_caller(receiver_id::text)
      );

    CREATE POLICY "dm_update_participants_guarded"
      ON public.direct_messages
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(sender_id::text)
        OR public.is_banterlore_owner(receiver_id::text)
      )
      WITH CHECK (
        public.is_banterlore_owner(sender_id::text)
        OR public.is_banterlore_owner(receiver_id::text)
      );

    CREATE POLICY "dm_delete_sender_only"
      ON public.direct_messages
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(sender_id::text)
      );

    DROP TRIGGER IF EXISTS trg_enforce_dm_update_rules ON public.direct_messages;
    CREATE TRIGGER trg_enforce_dm_update_rules
      BEFORE UPDATE ON public.direct_messages
      FOR EACH ROW
      EXECUTE FUNCTION public.enforce_dm_update_rules();

    DROP TRIGGER IF EXISTS trg_sync_dm_chat_attachment ON public.direct_messages;
    CREATE TRIGGER trg_sync_dm_chat_attachment
      AFTER INSERT OR UPDATE OF media_url ON public.direct_messages
      FOR EACH ROW
      WHEN (NEW.media_url IS NOT NULL)
      EXECUTE FUNCTION public.sync_dm_chat_attachment();

    CREATE INDEX IF NOT EXISTS idx_dm_sender_receiver_created
      ON public.direct_messages (sender_id, receiver_id, created_at DESC);
    CREATE INDEX IF NOT EXISTS idx_dm_receiver_unread
      ON public.direct_messages (receiver_id, is_read, created_at DESC);

    -- One-time idempotent backfill of existing DM attachments into public.chat_attachments
    INSERT INTO public.chat_attachments (
      bucket_id, object_path, message_id, uploader_id, sender_id, receiver_id, media_type, file_name, created_at
    )
    SELECT
      'chat-attachments',
      parsed.obj_path,
      dm.id,
      dm.sender_id::text,
      dm.sender_id::text,
      dm.receiver_id::text,
      to_jsonb(dm)->>'media_type',
      to_jsonb(dm)->>'file_name',
      COALESCE(dm.created_at, now())
    FROM public.direct_messages dm
    CROSS JOIN LATERAL (
      SELECT public.extract_chat_attachment_path(dm.media_url::text) AS obj_path
    ) parsed
    WHERE dm.media_url IS NOT NULL
      AND parsed.obj_path IS NOT NULL
    ON CONFLICT (object_path) DO NOTHING;
  END IF;

  IF to_regclass('public.chat_attachments') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.chat_attachments FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, DELETE ON TABLE public.chat_attachments TO authenticated;

    ALTER TABLE public.chat_attachments ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'chat_attachments'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.chat_attachments', pol.policyname);
    END LOOP;

    CREATE POLICY "chat_attachments_select_participants"
      ON public.chat_attachments
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(uploader_id)
        OR public.is_banterlore_owner(sender_id)
        OR public.is_banterlore_owner(receiver_id)
      );

    CREATE POLICY "chat_attachments_insert_uploader"
      ON public.chat_attachments
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(uploader_id)
        AND (sender_id IS NULL OR public.is_banterlore_owner(sender_id))
      );

    CREATE POLICY "chat_attachments_delete_uploader"
      ON public.chat_attachments
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(uploader_id)
        OR public.is_banterlore_owner(sender_id)
      );
  END IF;
END $$;

CREATE OR REPLACE FUNCTION public.mark_dm_thread_read(p_partner_id text)
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_count integer := 0;
BEGIN
  IF auth.uid() IS NULL OR p_partner_id IS NULL OR to_regclass('public.direct_messages') IS NULL THEN
    RETURN 0;
  END IF;

  UPDATE public.direct_messages dm
  SET is_read = true
  WHERE dm.is_read = false
    AND public.is_banterlore_owner(dm.receiver_id::text)
    AND public.same_banterlore_user(dm.sender_id::text, p_partner_id);

  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END;
$$;

REVOKE ALL ON FUNCTION public.mark_dm_thread_read(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.mark_dm_thread_read(text) TO authenticated, service_role;


-- ============================================================================
-- 5. USER POSTS PRIVACY BASELINE (public.user_posts)
-- ============================================================================
DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.user_posts') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.user_posts FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.user_posts TO anon;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.user_posts TO authenticated;

    ALTER TABLE public.user_posts ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'user_posts'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.user_posts', pol.policyname);
    END LOOP;

    CREATE POLICY "user_posts_select_anon"
      ON public.user_posts
      FOR SELECT
      TO anon
      USING (
        public.can_view_post(id::text)
      );

    CREATE POLICY "user_posts_select_visible"
      ON public.user_posts
      FOR SELECT
      TO authenticated
      USING (
        public.can_view_post(id::text)
        OR public.is_moderator_user()
      );

    CREATE POLICY "user_posts_insert_own"
      ON public.user_posts
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "user_posts_update_own_or_moderator"
      ON public.user_posts
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_moderator_user()
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text) OR public.is_moderator_user()
      );

    CREATE POLICY "user_posts_delete_own_or_moderator"
      ON public.user_posts
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_moderator_user()
      );
  END IF;
END $$;


-- ============================================================================
-- 6. COMMENTS & REPLIES (public.comments — AUDIT FIX #2)
-- ============================================================================
CREATE OR REPLACE FUNCTION public.enforce_comment_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_old jsonb := to_jsonb(OLD);
  v_new jsonb := to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass() THEN
    RETURN NEW;
  END IF;

  IF (v_new->>'id') IS DISTINCT FROM (v_old->>'id')
     OR (v_new->>'user_id') IS DISTINCT FROM (v_old->>'user_id')
     OR (v_new->>'post_id') IS DISTINCT FROM (v_old->>'post_id')
     OR (v_new->>'media_id') IS DISTINCT FROM (v_old->>'media_id')
     OR (v_new->>'story_id') IS DISTINCT FROM (v_old->>'story_id')
     OR (v_new->>'parent_id') IS DISTINCT FROM (v_old->>'parent_id') THEN
    RAISE EXCEPTION 'Comment ownership and target references are immutable' USING ERRCODE = '42501';
  END IF;

  RETURN NEW;
END;
$$;

DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.comments') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.comments FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.comments TO anon;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.comments TO authenticated;

    ALTER TABLE public.comments ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'comments'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.comments', pol.policyname);
    END LOOP;

    -- Target visibility checked WITHOUT authorship bypass
    CREATE POLICY "comments_select_anon"
      ON public.comments
      FOR SELECT
      TO anon
      USING (
        public.can_view_comment_target(to_jsonb(comments))
      );

    CREATE POLICY "comments_select_visible_target"
      ON public.comments
      FOR SELECT
      TO authenticated
      USING (
        public.can_view_comment_target(to_jsonb(comments))
        OR public.is_moderator_user()
      );

    CREATE POLICY "comments_insert_own"
      ON public.comments
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_comment_target(to_jsonb(comments))
      );

    CREATE POLICY "comments_update_own"
      ON public.comments
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_comment_target(to_jsonb(comments))
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_comment_target(to_jsonb(comments))
      );

    CREATE POLICY "comments_delete_own_or_creator"
      ON public.comments
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        OR public.is_comment_target_owner(to_jsonb(comments))
        OR public.is_moderator_user()
      );

    DROP TRIGGER IF EXISTS trg_enforce_comment_update_rules ON public.comments;
    CREATE TRIGGER trg_enforce_comment_update_rules
      BEFORE UPDATE ON public.comments
      FOR EACH ROW
      EXECUTE FUNCTION public.enforce_comment_update_rules();

    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'comments' AND column_name = 'media_id'
    ) THEN
      CREATE INDEX IF NOT EXISTS idx_comments_media_id ON public.comments (media_id, created_at);
    END IF;
    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'comments' AND column_name = 'story_id'
    ) THEN
      CREATE INDEX IF NOT EXISTS idx_comments_story_id ON public.comments (story_id, created_at);
    END IF;
  END IF;
END $$;


-- ============================================================================
-- 7. REACTIONS & POST LIKES (public.reactions)
-- ============================================================================
DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.reactions') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.reactions FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.reactions TO anon;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.reactions TO authenticated;

    ALTER TABLE public.reactions ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'reactions'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.reactions', pol.policyname);
    END LOOP;

    -- Never expose DM reactions outside DM participants; target visibility required
    CREATE POLICY "reactions_select_anon"
      ON public.reactions
      FOR SELECT
      TO anon
      USING (
        public.can_view_reaction_target(content_type::text, content_id::text)
      );

    CREATE POLICY "reactions_select_authorized"
      ON public.reactions
      FOR SELECT
      TO authenticated
      USING (
        public.can_view_reaction_target(content_type::text, content_id::text)
        OR (LOWER(COALESCE(content_type::text, '')) <> 'direct_message' AND public.is_platform_admin())
      );

    CREATE POLICY "reactions_insert_own"
      ON public.reactions
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_reaction_target(content_type::text, content_id::text)
      );

    CREATE POLICY "reactions_update_own"
      ON public.reactions
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_reaction_target(content_type::text, content_id::text)
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_reaction_target(content_type::text, content_id::text)
      );

    CREATE POLICY "reactions_delete_own"
      ON public.reactions
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        OR (LOWER(COALESCE(content_type::text, '')) <> 'direct_message' AND public.is_platform_admin())
      );

    CREATE INDEX IF NOT EXISTS idx_reactions_content_type_id
      ON public.reactions (content_type, content_id);
    CREATE INDEX IF NOT EXISTS idx_reactions_user_id
      ON public.reactions (user_id);
  END IF;
END $$;


-- ============================================================================
-- 8. REPOSTS & POST FAVORITES (public.reposts, public.post_favorites)
-- ============================================================================
DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.reposts') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.reposts FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.reposts TO anon;
    GRANT SELECT, INSERT, DELETE ON TABLE public.reposts TO authenticated;

    ALTER TABLE public.reposts ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'reposts'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.reposts', pol.policyname);
    END LOOP;

    CREATE POLICY "reposts_select_anon"
      ON public.reposts
      FOR SELECT
      TO anon
      USING (
        public.can_view_post(post_id::text)
      );

    CREATE POLICY "reposts_select_visible"
      ON public.reposts
      FOR SELECT
      TO authenticated
      USING (
        public.can_view_post(post_id::text)
        OR public.is_moderator_user()
      );

    CREATE POLICY "reposts_insert_own"
      ON public.reposts
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_post(post_id::text)
      );

    CREATE POLICY "reposts_delete_own"
      ON public.reposts
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    CREATE INDEX IF NOT EXISTS idx_reposts_post_id ON public.reposts (post_id);
    CREATE INDEX IF NOT EXISTS idx_reposts_user_id ON public.reposts (user_id, created_at DESC);
  END IF;

  IF to_regclass('public.post_favorites') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.post_favorites FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.post_favorites TO anon;
    GRANT SELECT, INSERT, DELETE ON TABLE public.post_favorites TO authenticated;

    ALTER TABLE public.post_favorites ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'post_favorites'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.post_favorites', pol.policyname);
    END LOOP;

    CREATE POLICY "post_favorites_select_anon"
      ON public.post_favorites
      FOR SELECT
      TO anon
      USING (
        public.can_view_post(post_id::text)
        AND EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE (p.user_id::text = post_favorites.user_id::text OR p.id::text = post_favorites.user_id::text)
            AND COALESCE(p.show_favorites, true) = true
            AND public.can_view_profile_content(p.user_id::text)
        )
      );

    CREATE POLICY "post_favorites_select_scoped"
      ON public.post_favorites
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        OR public.is_platform_admin()
        OR (
          public.can_view_post(post_id::text)
          AND EXISTS (
            SELECT 1 FROM public.profiles p
            WHERE (p.user_id::text = post_favorites.user_id::text OR p.id::text = post_favorites.user_id::text)
              AND COALESCE(p.show_favorites, true) = true
              AND public.can_view_profile_content(p.user_id::text)
          )
        )
      );

    CREATE POLICY "post_favorites_insert_own"
      ON public.post_favorites
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_post(post_id::text)
      );

    CREATE POLICY "post_favorites_delete_own"
      ON public.post_favorites
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    CREATE INDEX IF NOT EXISTS idx_post_favorites_post_id ON public.post_favorites (post_id);
    CREATE INDEX IF NOT EXISTS idx_post_favorites_user_id ON public.post_favorites (user_id, created_at DESC);
  END IF;
END $$;


-- ============================================================================
-- 9. STORIES, STORY LIKES & STORY VIEWS (public.stories, story_likes, story_views)
-- ============================================================================
DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.stories') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.stories FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.stories TO anon;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.stories TO authenticated;

    ALTER TABLE public.stories ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'stories'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.stories', pol.policyname);
    END LOOP;

    CREATE POLICY "stories_select_anon"
      ON public.stories
      FOR SELECT
      TO anon
      USING (
        public.can_view_story(id::text)
      );

    CREATE POLICY "stories_select_authorized"
      ON public.stories
      FOR SELECT
      TO authenticated
      USING (
        public.can_view_story(id::text)
        OR public.is_moderator_user()
        OR public.is_editor_user()
      );

    CREATE POLICY "stories_insert_own"
      ON public.stories
      FOR INSERT
      TO authenticated
      WITH CHECK (
        (NULLIF(to_jsonb(stories)->>'author_id', '') IS NOT NULL AND public.is_banterlore_owner(to_jsonb(stories)->>'author_id'))
        OR (NULLIF(to_jsonb(stories)->>'submitted_by', '') IS NOT NULL AND public.is_banterlore_owner(to_jsonb(stories)->>'submitted_by'))
        OR (NULLIF(to_jsonb(stories)->>'user_id', '') IS NOT NULL AND public.is_banterlore_owner(to_jsonb(stories)->>'user_id'))
        OR public.is_editor_user()
      );

    CREATE POLICY "stories_update_own_or_editor"
      ON public.stories
      FOR UPDATE
      TO authenticated
      USING (
        public.is_story_owner(id::text) OR public.is_moderator_user() OR public.is_editor_user()
      )
      WITH CHECK (
        public.is_story_owner(id::text) OR public.is_moderator_user() OR public.is_editor_user()
      );

    CREATE POLICY "stories_delete_own_or_moderator"
      ON public.stories
      FOR DELETE
      TO authenticated
      USING (
        public.is_story_owner(id::text) OR public.is_moderator_user() OR public.is_editor_user()
      );
  END IF;

  IF to_regclass('public.story_likes') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.story_likes FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.story_likes TO authenticated;

    ALTER TABLE public.story_likes ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'story_likes'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.story_likes', pol.policyname);
    END LOOP;

    CREATE POLICY "story_likes_select_scoped"
      ON public.story_likes
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        OR public.is_story_owner(story_id::text)
        OR public.is_platform_admin()
      );

    CREATE POLICY "story_likes_insert_own"
      ON public.story_likes
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_story(story_id::text)
      );

    CREATE POLICY "story_likes_update_own"
      ON public.story_likes
      FOR UPDATE
      TO authenticated
      USING (public.is_banterlore_owner(user_id::text))
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_story(story_id::text)
      );

    CREATE POLICY "story_likes_delete_own"
      ON public.story_likes
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    CREATE INDEX IF NOT EXISTS idx_story_likes_story_user ON public.story_likes (story_id, user_id);
  END IF;

  IF to_regclass('public.story_views') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.story_views FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, UPDATE ON TABLE public.story_views TO authenticated;

    ALTER TABLE public.story_views ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'story_views'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.story_views', pol.policyname);
    END LOOP;

    CREATE POLICY "story_views_select_owner_or_viewer"
      ON public.story_views
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
        OR public.is_story_owner(story_id::text)
        OR public.is_platform_admin()
      );

    CREATE POLICY "story_views_insert_own"
      ON public.story_views
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_story(story_id::text)
      );

    CREATE POLICY "story_views_update_own"
      ON public.story_views
      FOR UPDATE
      TO authenticated
      USING (public.is_banterlore_owner(user_id::text))
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
        AND public.can_view_story(story_id::text)
      );

    CREATE INDEX IF NOT EXISTS idx_story_views_story_user ON public.story_views (story_id, user_id);
  END IF;
END $$;


-- ============================================================================
-- 10. FOLLOWS, BLOCKED_USERS & USER_ROLES (Explicit RLS + Privileges)
-- ============================================================================
DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.follows') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.follows FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.follows TO anon;
    GRANT SELECT, INSERT, DELETE ON TABLE public.follows TO authenticated;

    ALTER TABLE public.follows ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'follows'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.follows', pol.policyname);
    END LOOP;

    CREATE POLICY "follows_select_anon"
      ON public.follows
      FOR SELECT
      TO anon
      USING (
        public.can_view_profile_content(following_id::text)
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

  IF to_regclass('public.blocked_users') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.blocked_users FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, DELETE ON TABLE public.blocked_users TO authenticated;

    ALTER TABLE public.blocked_users ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'blocked_users'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.blocked_users', pol.policyname);
    END LOOP;

    -- Block lists are private to the blocker
    CREATE POLICY "blocked_users_select_own"
      ON public.blocked_users
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(blocker_id::text) OR public.is_platform_admin()
      );

    CREATE POLICY "blocked_users_insert_own"
      ON public.blocked_users
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(blocker_id::text)
        AND NOT public.same_banterlore_user(blocker_id::text, blocked_id::text)
      );

    CREATE POLICY "blocked_users_delete_own"
      ON public.blocked_users
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(blocker_id::text) OR public.is_platform_admin()
      );
  END IF;

  IF to_regclass('public.user_roles') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.user_roles FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.user_roles TO authenticated;

    ALTER TABLE public.user_roles ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'user_roles'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.user_roles', pol.policyname);
    END LOOP;

    -- Users can only read their own role(s); only platform admins read/modify all roles
    CREATE POLICY "user_roles_select_own_or_admin"
      ON public.user_roles
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    CREATE POLICY "user_roles_insert_platform_admin_only"
      ON public.user_roles
      FOR INSERT
      TO authenticated
      WITH CHECK (public.is_platform_admin());

    CREATE POLICY "user_roles_update_platform_admin_only"
      ON public.user_roles
      FOR UPDATE
      TO authenticated
      USING (public.is_platform_admin())
      WITH CHECK (public.is_platform_admin());

    CREATE POLICY "user_roles_delete_platform_admin_only"
      ON public.user_roles
      FOR DELETE
      TO authenticated
      USING (public.is_platform_admin());
  END IF;
END $$;


-- ============================================================================
-- 11. NOTIFICATIONS & USER_NOTIFICATIONS (AUDIT FIX #1 & #4)
-- ============================================================================
-- Trigger is SECURITY INVOKER (never SECURITY DEFINER!).
-- Only platform admins can directly insert/update/delete notifications;
-- moderators/support/regular users invoke the 'send-notification' Edge Function.
-- ============================================================================

CREATE OR REPLACE FUNCTION public.enforce_user_notification_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_old jsonb := to_jsonb(OLD);
  v_new jsonb := to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass() THEN
    RETURN NEW;
  END IF;

  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF public.is_platform_admin() THEN
    RETURN NEW;
  END IF;

  IF (v_new - ARRAY['is_read', 'read_at', 'updated_at'])
     IS DISTINCT FROM (v_old - ARRAY['is_read', 'read_at', 'updated_at']) THEN
    RAISE EXCEPTION 'Recipients may only update read state on user_notifications' USING ERRCODE = '42501';
  END IF;

  RETURN NEW;
END;
$$;

DO $$
DECLARE pol record;
BEGIN
  IF to_regclass('public.notifications') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.notifications FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.notifications TO authenticated;

    ALTER TABLE public.notifications ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'notifications'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.notifications', pol.policyname);
    END LOOP;

    CREATE POLICY "notifications_select_recipient_or_admin"
      ON public.notifications
      FOR SELECT
      TO authenticated
      USING (
        public.is_platform_admin()
        OR EXISTS (
          SELECT 1
          FROM public.user_notifications un
          WHERE un.notification_id = notifications.id
            AND public.is_banterlore_owner(un.user_id::text)
        )
      );

    CREATE POLICY "notifications_insert_admin_only"
      ON public.notifications
      FOR INSERT
      TO authenticated
      WITH CHECK (public.is_platform_admin());

    CREATE POLICY "notifications_update_admin_only"
      ON public.notifications
      FOR UPDATE
      TO authenticated
      USING (public.is_platform_admin())
      WITH CHECK (public.is_platform_admin());

    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'post_id'
    ) THEN
      CREATE POLICY "notifications_delete_admin_or_post_owner"
        ON public.notifications
        FOR DELETE
        TO authenticated
        USING (
          public.is_platform_admin()
          OR (
            post_id IS NOT NULL
            AND EXISTS (
              SELECT 1 FROM public.user_posts up
              WHERE up.id::text = notifications.post_id::text
                AND public.is_banterlore_owner(up.user_id::text)
            )
          )
        );
    ELSE
      CREATE POLICY "notifications_delete_admin_only"
        ON public.notifications
        FOR DELETE
        TO authenticated
        USING (public.is_platform_admin());
    END IF;
  END IF;

  IF to_regclass('public.user_notifications') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.user_notifications FROM PUBLIC, anon, authenticated;
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.user_notifications TO authenticated;

    ALTER TABLE public.user_notifications ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'user_notifications'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.user_notifications', pol.policyname);
    END LOOP;

    CREATE POLICY "user_notifications_select_own"
      ON public.user_notifications
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    CREATE POLICY "user_notifications_insert_admin_only"
      ON public.user_notifications
      FOR INSERT
      TO authenticated
      WITH CHECK (public.is_platform_admin());

    CREATE POLICY "user_notifications_update_own"
      ON public.user_notifications
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    CREATE POLICY "user_notifications_delete_own_or_admin"
      ON public.user_notifications
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text) OR public.is_platform_admin()
      );

    DROP TRIGGER IF EXISTS trg_enforce_user_notification_update_rules ON public.user_notifications;
    CREATE TRIGGER trg_enforce_user_notification_update_rules
      BEFORE UPDATE ON public.user_notifications
      FOR EACH ROW
      EXECUTE FUNCTION public.enforce_user_notification_update_rules();

    CREATE INDEX IF NOT EXISTS idx_user_notifications_user_unread
      ON public.user_notifications (user_id, is_read, created_at DESC);
  END IF;
END $$;


-- ============================================================================
-- 12. USER PROFILES PRIVACY, COLUMN PRIVILEGES & SAFE RPCs (AUDIT FIX #1 & #3)
-- ============================================================================
--   * Trigger is SECURITY INVOKER (no current_user bypass).
--   * Table-level SELECT on public.profiles is revoked from anon & authenticated;
--     column-level SELECT is granted ONLY on non-PII discovery columns.
--   * Sensitive PII columns (phone_number, date_of_birth, device_token,
--     verified_legal_name, verified_at, name_last_changed_at, email) CANNOT be
--     queried directly from public.profiles by anon or third parties.
--   * Own PII is served exclusively via get_own_phone_number(),
--     get_own_date_of_birth(), and get_own_private_profile().
--   * Contact matching uses match_phone_contacts(p_suffixes text[]) without
--     ever returning raw phone numbers over the network.
-- ============================================================================

CREATE OR REPLACE FUNCTION public.enforce_profile_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_old jsonb := to_jsonb(OLD);
  v_new jsonb := to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass()
     OR current_setting('app.bypass_profile_guard', true) = 'on' THEN
    RETURN NEW;
  END IF;

  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF public.is_platform_admin() THEN
    RETURN NEW;
  END IF;

  -- Prevent ownership transfer, verification spoofing, device_token tampering,
  -- or bypassing the 30-day name-change cooldown lock.
  IF (v_new->>'id') IS DISTINCT FROM (v_old->>'id')
     OR (v_new->>'user_id') IS DISTINCT FROM (v_old->>'user_id')
     OR (v_new->>'created_at') IS DISTINCT FROM (v_old->>'created_at')
     OR (v_new->>'is_verified') IS DISTINCT FROM (v_old->>'is_verified')
     OR (v_new->>'verified_legal_name') IS DISTINCT FROM (v_old->>'verified_legal_name')
     OR (v_new->>'verified_at') IS DISTINCT FROM (v_old->>'verified_at')
     OR (v_new->>'name_last_changed_at') IS DISTINCT FROM (v_old->>'name_last_changed_at')
     OR (v_new->>'device_token') IS DISTINCT FROM (v_old->>'device_token') THEN
    RAISE EXCEPTION 'Protected profile identity or verification fields cannot be modified directly' USING ERRCODE = '42501';
  END IF;

  RETURN NEW;
END;
$$;

DO $$
DECLARE
  pol record;
  v_safe_cols text;
  v_view_cols text;
BEGIN
  IF to_regclass('public.profiles') IS NOT NULL THEN
    -- 12a. Strict RLS policies on public.profiles
    ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;

    FOR pol IN
      SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'profiles'
    LOOP
      EXECUTE format('DROP POLICY IF EXISTS %I ON public.profiles', pol.policyname);
    END LOOP;

    CREATE POLICY "profiles_select_public_discovery"
      ON public.profiles
      FOR SELECT
      TO anon, authenticated
      USING (true);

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

    DROP TRIGGER IF EXISTS trg_enforce_profile_update_rules ON public.profiles;
    CREATE TRIGGER trg_enforce_profile_update_rules
      BEFORE UPDATE ON public.profiles
      FOR EACH ROW
      EXECUTE FUNCTION public.enforce_profile_update_rules();

    -- 12b. Column-level privilege lockdown on sensitive PII columns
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

    -- 12c. Canonical safe discovery view: public.public_profiles
    SELECT string_agg('p.' || quote_ident(c.column_name), ', ' ORDER BY c.ordinal_position)
    INTO v_view_cols
    FROM information_schema.columns c
    WHERE c.table_schema = 'public'
      AND c.table_name = 'profiles'
      AND c.column_name IN (
        'id', 'user_id', 'username', 'display_name', 'avatar_url', 'cover_photo_url',
        'bio', 'gender', 'country', 'country_code', 'currency_code', 'is_public',
        'is_verified', 'niche', 'primary_domain', 'selected_domains', 'specializations',
        'apple_music_artist_id', 'pinned_content_id', 'pinned_content_type',
        'show_email', 'show_phone', 'show_subscribers_list', 'show_reposts',
        'show_favorites', 'show_liked', 'show_tagged', 'subscription_price_ksh',
        'subscribers_free_all_content', 'posts_count', 'created_at', 'updated_at'
      );

    IF v_view_cols IS NOT NULL THEN
      EXECUTE format(
        'CREATE OR REPLACE VIEW public.public_profiles WITH (security_invoker = true) AS SELECT %s FROM public.profiles p',
        v_view_cols
      );
      REVOKE ALL ON TABLE public.public_profiles FROM PUBLIC;
      GRANT SELECT ON TABLE public.public_profiles TO anon, authenticated, service_role;
    END IF;
  END IF;
END $$;

-- Own-profile private field RPCs (caller reads ONLY their own PII)
CREATE OR REPLACE FUNCTION public.get_own_phone_number()
RETURNS text
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT (to_jsonb(p)->>'phone_number')::text
  FROM public.profiles p
  WHERE auth.uid() IS NOT NULL
    AND p.user_id = auth.uid()
  LIMIT 1;
$$;

REVOKE ALL ON FUNCTION public.get_own_phone_number() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_own_phone_number() TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_own_date_of_birth()
RETURNS text
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT (to_jsonb(p)->>'date_of_birth')::text
  FROM public.profiles p
  WHERE auth.uid() IS NOT NULL
    AND p.user_id = auth.uid()
  LIMIT 1;
$$;

REVOKE ALL ON FUNCTION public.get_own_date_of_birth() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_own_date_of_birth() TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_own_private_profile()
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_row jsonb;
BEGIN
  IF auth.uid() IS NULL THEN
    RETURN NULL;
  END IF;

  SELECT jsonb_build_object(
    'user_id', p.user_id,
    'phone_number', to_jsonb(p)->>'phone_number',
    'date_of_birth', to_jsonb(p)->>'date_of_birth',
    'verified_legal_name', to_jsonb(p)->>'verified_legal_name',
    'verified_at', to_jsonb(p)->>'verified_at',
    'name_last_changed_at', to_jsonb(p)->>'name_last_changed_at'
  )
  INTO v_row
  FROM public.profiles p
  WHERE p.user_id = auth.uid()
  LIMIT 1;

  RETURN v_row;
END;
$$;

REVOKE ALL ON FUNCTION public.get_own_private_profile() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_own_private_profile() TO authenticated, service_role;

-- Privacy-preserving phone contact matching (returns ONLY matched public info + suffix, NEVER raw phone_number)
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
  v_clean_suffixes text[];
BEGIN
  IF auth.uid() IS NULL OR p_suffixes IS NULL THEN
    RETURN;
  END IF;

  SELECT ARRAY(
    SELECT DISTINCT right(regexp_replace(s, '[^0-9]', '', 'g'), 8)
    FROM unnest(p_suffixes) AS s
    WHERE length(regexp_replace(s, '[^0-9]', '', 'g')) >= 7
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
  WHERE p.user_id <> auth.uid()
    AND p.phone_number IS NOT NULL
    AND length(regexp_replace(p.phone_number::text, '[^0-9]', '', 'g')) >= 7
    AND right(regexp_replace(p.phone_number::text, '[^0-9]', '', 'g'), 8) = ANY (v_clean_suffixes)
    AND NOT public.is_blocked_between_caller(p.user_id::text)
  LIMIT 250;
END;
$$;

REVOKE ALL ON FUNCTION public.match_phone_contacts(text[]) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.match_phone_contacts(text[]) TO authenticated, service_role;


-- ============================================================================
-- 13. HARDENING LEGACY 20261111 INVITE, VERIFICATION & PURGE RPCs (AUDIT FIX #7)
-- ============================================================================

-- CRITICAL: Revoke anonymous & authenticated access to purge_all_posts()!
DO $$
BEGIN
  IF to_regprocedure('public.purge_all_posts()') IS NOT NULL THEN
    REVOKE ALL ON FUNCTION public.purge_all_posts() FROM PUBLIC, anon, authenticated;
    GRANT EXECUTE ON FUNCTION public.purge_all_posts() TO service_role;
  END IF;
END $$;

-- Lock invites & verification_payments grants explicitly
DO $$
BEGIN
  IF to_regclass('public.invites') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.invites FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.invites TO authenticated;
  END IF;
  IF to_regclass('public.verification_payments') IS NOT NULL THEN
    REVOKE ALL ON TABLE public.verification_payments FROM PUBLIC, anon, authenticated;
    GRANT SELECT ON TABLE public.verification_payments TO authenticated;
  END IF;
END $$;

-- Re-harden apply_verified_identity: ONLY callable by service_role (paystack-badge-webhook)
CREATE OR REPLACE FUNCTION public.apply_verified_identity(
  p_user_id UUID,
  p_legal_name TEXT,
  p_paystack_reference TEXT,
  p_customer_code TEXT DEFAULT NULL,
  p_raw_payload JSONB DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_clean_legal_name TEXT;
  v_final_display_name TEXT;
  v_existing_count INT;
  v_current_handle TEXT;
BEGIN
  IF NOT public.is_trusted_db_bypass() THEN
    RETURN jsonb_build_object('success', false, 'error', 'Verification must be processed by payment webhook');
  END IF;

  v_clean_legal_name := trim(COALESCE(p_legal_name, ''));
  IF v_clean_legal_name = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Legal name is empty');
  END IF;

  SELECT username INTO v_current_handle FROM public.profiles WHERE user_id = p_user_id;

  SELECT COUNT(*) INTO v_existing_count
  FROM public.profiles
  WHERE lower(display_name) = lower(v_clean_legal_name) AND user_id <> p_user_id;

  IF v_existing_count > 0 THEN
    IF v_current_handle IS NOT NULL AND trim(v_current_handle) <> '' THEN
      v_final_display_name := v_clean_legal_name || ' (@' || trim(v_current_handle) || ')';
    ELSE
      v_final_display_name := v_clean_legal_name || ' ' || (v_existing_count + 1);
    END IF;
  ELSE
    v_final_display_name := v_clean_legal_name;
  END IF;

  PERFORM set_config('app.bypass_profile_guard', 'on', true);

  UPDATE public.profiles
  SET display_name = v_final_display_name,
      verified_legal_name = v_clean_legal_name,
      is_verified = true,
      verified_at = NOW()
  WHERE user_id = p_user_id;

  INSERT INTO public.verification_payments (
    user_id, paystack_reference, amount, currency, status, verified_legal_name, customer_code, raw_payload
  ) VALUES (
    p_user_id, p_paystack_reference, 1.00, 'KES', 'success', v_clean_legal_name, p_customer_code, p_raw_payload
  )
  ON CONFLICT (paystack_reference) DO NOTHING;

  RETURN jsonb_build_object(
    'success', true,
    'display_name', v_final_display_name,
    'is_verified', true,
    'verified_legal_name', v_clean_legal_name
  );
END;
$$;

REVOKE ALL ON FUNCTION public.apply_verified_identity(UUID, TEXT, TEXT, TEXT, JSONB) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.apply_verified_identity(UUID, TEXT, TEXT, TEXT, JSONB) TO service_role;

-- Re-harden record_invite: requires authenticated caller matching p_invitee_id
CREATE OR REPLACE FUNCTION public.record_invite(
  p_inviter_id UUID,
  p_invitee_id UUID,
  p_device_token TEXT,
  p_ip_address TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_inviter_device TEXT;
  v_existing_invite UUID;
  v_existing_post_count INT := 0;
  v_status TEXT := 'pending_post';
  v_valid_invites_count INT;
  v_pending_invites_count INT;
  v_can_claim BOOLEAN;
BEGIN
  IF NOT public.is_trusted_db_bypass() AND (auth.uid() IS NULL OR auth.uid() <> p_invitee_id) THEN
    RETURN jsonb_build_object('success', false, 'error', 'Unauthorized invite recording');
  END IF;

  IF p_inviter_id IS NULL OR p_invitee_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'Invalid user parameters');
  END IF;

  IF p_device_token IS NULL OR trim(p_device_token) = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Device token is required');
  END IF;

  IF p_inviter_id = p_invitee_id THEN
    RETURN jsonb_build_object('success', false, 'error', 'Self-invitation is prohibited');
  END IF;

  SELECT device_token INTO v_inviter_device FROM public.profiles WHERE user_id = p_inviter_id;
  IF v_inviter_device IS NOT NULL AND v_inviter_device = p_device_token THEN
    INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status, flag_reason)
    VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'flagged', 'Same device as inviter');

    RETURN jsonb_build_object('success', false, 'error', 'Fraud detected: Inviter and invitee share the same physical device');
  END IF;

  SELECT id INTO v_existing_invite FROM public.invites
  WHERE device_token = p_device_token AND status = 'valid';

  IF v_existing_invite IS NOT NULL THEN
    INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status, flag_reason)
    VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'flagged', 'Device already invited previously');

    RETURN jsonb_build_object('success', false, 'error', 'This device has already been invited');
  END IF;

  SELECT COUNT(*) INTO v_existing_post_count
  FROM public.user_posts
  WHERE user_id = p_invitee_id;

  IF v_existing_post_count > 0 THEN
    v_status := 'valid';
  ELSE
    v_status := 'pending_post';
  END IF;

  INSERT INTO public.invites (
    inviter_id, invitee_id, device_token, ip_address, status, activated_at
  ) VALUES (
    p_inviter_id, p_invitee_id, p_device_token, p_ip_address, v_status,
    CASE WHEN v_status = 'valid' THEN NOW() ELSE NULL END
  );

  PERFORM set_config('app.bypass_profile_guard', 'on', true);

  UPDATE public.profiles
  SET device_token = p_device_token
  WHERE user_id = p_invitee_id AND (device_token IS NULL OR device_token = '');

  SELECT COUNT(*) INTO v_valid_invites_count
  FROM public.invites
  WHERE inviter_id = p_inviter_id AND status = 'valid';

  SELECT COUNT(*) INTO v_pending_invites_count
  FROM public.invites
  WHERE inviter_id = p_inviter_id AND status = 'pending_post';

  v_can_claim := (v_valid_invites_count >= 10);

  RETURN jsonb_build_object(
    'success', true,
    'status', v_status,
    'valid_count', v_valid_invites_count,
    'pending_count', v_pending_invites_count,
    'can_claim_badge', v_can_claim,
    'requires_post', (v_status = 'pending_post')
  );
END;
$$;

REVOKE ALL ON FUNCTION public.record_invite(UUID, UUID, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.record_invite(UUID, UUID, TEXT, TEXT) TO authenticated, service_role;

-- Re-harden get_invite_status: requires authenticated caller matching p_user_id
CREATE OR REPLACE FUNCTION public.get_invite_status(p_user_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_valid_count INT;
  v_pending_count INT;
  v_is_verified BOOLEAN;
  v_name_last_changed TIMESTAMPTZ;
  v_can_claim BOOLEAN;
  v_cooldown_remaining_days INT := 0;
BEGIN
  IF NOT public.is_trusted_db_bypass() AND (auth.uid() IS NULL OR auth.uid() <> p_user_id) THEN
    RETURN jsonb_build_object('error', 'Unauthorized');
  END IF;

  SELECT is_verified, name_last_changed_at
  INTO v_is_verified, v_name_last_changed
  FROM public.profiles
  WHERE user_id = p_user_id;

  SELECT COUNT(*) INTO v_valid_count
  FROM public.invites
  WHERE inviter_id = p_user_id AND status = 'valid';

  SELECT COUNT(*) INTO v_pending_count
  FROM public.invites
  WHERE inviter_id = p_user_id AND status = 'pending_post';

  v_can_claim := (v_valid_count >= 10) AND (COALESCE(v_is_verified, false) = false);

  IF v_name_last_changed IS NOT NULL THEN
    v_cooldown_remaining_days := GREATEST(0, 30 - EXTRACT(DAY FROM (NOW() - v_name_last_changed))::INT);
  END IF;

  RETURN jsonb_build_object(
    'valid_invites_count', COALESCE(v_valid_count, 0),
    'pending_invites_count', COALESCE(v_pending_count, 0),
    'target_invites', 10,
    'can_claim_badge', v_can_claim,
    'is_verified', COALESCE(v_is_verified, false),
    'cooldown_remaining_days', v_cooldown_remaining_days,
    'is_name_locked', (v_cooldown_remaining_days > 0)
  );
END;
$$;

REVOKE ALL ON FUNCTION public.get_invite_status(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_invite_status(UUID) TO authenticated, service_role;

-- Re-harden update_user_identity: requires authenticated caller matching p_user_id
CREATE OR REPLACE FUNCTION public.update_user_identity(
  p_user_id UUID,
  p_new_display_name TEXT,
  p_new_handle TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_current_display_name TEXT;
  v_current_handle TEXT;
  v_is_verified BOOLEAN;
  v_name_last_changed TIMESTAMPTZ;
  v_days_since_change INT;
  v_badge_revoked BOOLEAN := false;
  v_clean_name TEXT;
  v_clean_handle TEXT;
  v_existing_handle_user UUID;
BEGIN
  IF NOT public.is_trusted_db_bypass() AND (auth.uid() IS NULL OR auth.uid() <> p_user_id) THEN
    RETURN jsonb_build_object('success', false, 'error', 'Unauthorized');
  END IF;

  SELECT display_name, username, is_verified, name_last_changed_at
  INTO v_current_display_name, v_current_handle, v_is_verified, v_name_last_changed
  FROM public.profiles
  WHERE user_id = p_user_id;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('success', false, 'error', 'Profile not found');
  END IF;

  v_clean_name := trim(COALESCE(p_new_display_name, ''));
  v_clean_handle := lower(trim(COALESCE(p_new_handle, '')));
  v_clean_handle := replace(v_clean_handle, '@', '');

  IF v_clean_name = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Display name cannot be empty');
  END IF;

  IF v_clean_handle = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Handle cannot be empty');
  END IF;

  IF v_name_last_changed IS NOT NULL THEN
    v_days_since_change := EXTRACT(DAY FROM (NOW() - v_name_last_changed))::INT;
    IF v_days_since_change < 30 THEN
      RETURN jsonb_build_object(
        'success', false,
        'error', 'Name and handle edits are locked for ' || (30 - v_days_since_change) || ' more days',
        'remaining_days', (30 - v_days_since_change)
      );
    END IF;
  END IF;

  IF v_clean_handle <> lower(COALESCE(v_current_handle, '')) THEN
    SELECT user_id INTO v_existing_handle_user
    FROM public.profiles
    WHERE lower(username) = v_clean_handle AND user_id <> p_user_id;

    IF v_existing_handle_user IS NOT NULL THEN
      RETURN jsonb_build_object('success', false, 'error', 'Handle is already taken by another creator');
    END IF;
  END IF;

  IF v_clean_name <> COALESCE(v_current_display_name, '') OR v_clean_handle <> lower(COALESCE(v_current_handle, '')) THEN
    IF COALESCE(v_is_verified, false) = true THEN
      v_badge_revoked := true;
    END IF;

    PERFORM set_config('app.bypass_profile_guard', 'on', true);

    UPDATE public.profiles
    SET display_name = v_clean_name,
        username = v_clean_handle,
        is_verified = CASE WHEN v_badge_revoked THEN false ELSE is_verified END,
        name_last_changed_at = NOW()
    WHERE user_id = p_user_id;

    RETURN jsonb_build_object(
      'success', true,
      'display_name', v_clean_name,
      'handle', v_clean_handle,
      'is_verified', CASE WHEN v_badge_revoked THEN false ELSE v_is_verified END,
      'badge_revoked', v_badge_revoked,
      'locked_for_days', 30
    );
  ELSE
    RETURN jsonb_build_object(
      'success', true,
      'display_name', v_clean_name,
      'handle', v_clean_handle,
      'is_verified', v_is_verified,
      'badge_revoked', false,
      'locked_for_days', 0
    );
  END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.update_user_identity(UUID, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.update_user_identity(UUID, TEXT, TEXT) TO authenticated, service_role;


-- ============================================================================
-- 14. SUPABASE STORAGE SECURITY FOR 'chat-attachments' BUCKET (AUDIT FIX #5)
-- ============================================================================
--   * Sets chat-attachments bucket public = false.
--   * Dynamically drops ALL policies on storage.objects referencing
--     'chat-attachments' (preventing lingering permissive policies with
--     unknown names).
--   * Uses storage.objects.owner = auth.uid() (uuid) + folder prefix checks +
--     canonical public.is_chat_attachment_participant(name).
--   * Feed post uploads via Cloudflare R2 ('media-uploads' via r2-storage)
--     remain completely untouched.
-- ============================================================================

INSERT INTO storage.buckets (id, name, public)
VALUES ('chat-attachments', 'chat-attachments', false)
ON CONFLICT (id) DO UPDATE SET public = false;

DO $$
DECLARE
  pol record;
BEGIN
  FOR pol IN
    SELECT policyname
    FROM pg_policies
    WHERE schemaname = 'storage'
      AND tablename = 'objects'
      AND (
        policyname ILIKE '%chat%attach%'
        OR COALESCE(qual, '') ILIKE '%chat-attachments%'
        OR COALESCE(with_check, '') ILIKE '%chat-attachments%'
      )
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON storage.objects', pol.policyname);
  END LOOP;

  -- Strictly participant/owner read (NO anon, NO moderators/support, NO URL substring matching)
  CREATE POLICY "chat_attachments_private_read"
    ON storage.objects
    FOR SELECT
    TO authenticated
    USING (
      bucket_id = 'chat-attachments'
      AND (
        owner = auth.uid()
        OR public.is_banterlore_owner((storage.foldername(name))[1])
        OR public.is_chat_attachment_participant(name)
      )
    );

  CREATE POLICY "chat_attachments_owner_insert"
    ON storage.objects
    FOR INSERT
    TO authenticated
    WITH CHECK (
      bucket_id = 'chat-attachments'
      AND auth.uid() IS NOT NULL
      AND (owner IS NULL OR owner = auth.uid())
      AND (
        public.is_banterlore_owner((storage.foldername(name))[1])
        OR name LIKE ('%/' || auth.uid()::text || '-%')
        OR EXISTS (
          SELECT 1 FROM public.profiles p
          WHERE p.user_id = auth.uid()
            AND name LIKE ('%/' || p.id::text || '-%')
        )
      )
    );

  CREATE POLICY "chat_attachments_owner_update"
    ON storage.objects
    FOR UPDATE
    TO authenticated
    USING (bucket_id = 'chat-attachments' AND owner = auth.uid())
    WITH CHECK (bucket_id = 'chat-attachments' AND owner = auth.uid());

  CREATE POLICY "chat_attachments_owner_delete"
    ON storage.objects
    FOR DELETE
    TO authenticated
    USING (bucket_id = 'chat-attachments' AND owner = auth.uid());
EXCEPTION
  WHEN insufficient_privilege THEN
    RAISE NOTICE 'Skipped storage.objects policy drop/create due to role ownership; run as postgres/supabase_admin in SQL Editor.';
END $$;

-- ============================================================================
-- 15. EDGE FUNCTION SECURITY TABLES, INDEXES & ATOMIC RPCs
-- ============================================================================

-- 15a. Song Requests (verifiable backing table for song_request notifications)
CREATE TABLE IF NOT EXISTS public.song_requests (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  track_id TEXT NOT NULL,
  track_name TEXT NOT NULL,
  artist_name TEXT,
  artist_user_id TEXT NOT NULL,
  requester_user_id TEXT NOT NULL,
  requester_name TEXT,
  artwork_url TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_song_requests_requester_artist_created
  ON public.song_requests (requester_user_id, artist_user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_song_requests_artist_created
  ON public.song_requests (artist_user_id, created_at DESC);

REVOKE ALL ON TABLE public.song_requests FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, DELETE ON TABLE public.song_requests TO authenticated;

DO $$
DECLARE pol record;
BEGIN
  ALTER TABLE public.song_requests ENABLE ROW LEVEL SECURITY;
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'song_requests'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.song_requests', pol.policyname);
  END LOOP;

  CREATE POLICY "song_requests_select_visible"
    ON public.song_requests
    FOR SELECT
    TO authenticated
    USING (
      public.is_banterlore_owner(requester_user_id::text)
      OR public.is_banterlore_owner(artist_user_id::text)
      OR public.is_platform_admin()
    );

  CREATE POLICY "song_requests_insert_own"
    ON public.song_requests
    FOR INSERT
    TO authenticated
    WITH CHECK (
      public.is_banterlore_owner(requester_user_id::text)
      AND NOT public.same_banterlore_user(requester_user_id::text, artist_user_id::text)
      AND NOT public.is_blocked_between_caller(artist_user_id::text)
    );

  CREATE POLICY "song_requests_delete_own_or_admin"
    ON public.song_requests
    FOR DELETE
    TO authenticated
    USING (
      public.is_banterlore_owner(requester_user_id::text)
      OR public.is_platform_admin()
    );
END $$;

-- 15b. Exact attachment path column on direct_messages & group/delete metadata on chat_attachments
DO $$
BEGIN
  IF to_regclass('public.direct_messages') IS NOT NULL THEN
    ALTER TABLE public.direct_messages ADD COLUMN IF NOT EXISTS attachment_path TEXT;
    CREATE INDEX IF NOT EXISTS idx_dm_attachment_path
      ON public.direct_messages (attachment_path)
      WHERE attachment_path IS NOT NULL;
  END IF;

  IF to_regclass('public.chat_attachments') IS NOT NULL THEN
    ALTER TABLE public.chat_attachments
      ADD COLUMN IF NOT EXISTS group_id UUID,
      ADD COLUMN IF NOT EXISTS is_deleted BOOLEAN NOT NULL DEFAULT false;

    CREATE INDEX IF NOT EXISTS idx_chat_attachments_bucket_path
      ON public.chat_attachments (bucket_id, object_path)
      WHERE is_deleted = false;
    CREATE INDEX IF NOT EXISTS idx_chat_attachments_message_active
      ON public.chat_attachments (message_id)
      WHERE is_deleted = false;
  END IF;
END $$;

-- 15c. Notification event metadata, deduplication & unique recipient constraint
DO $$
BEGIN
  IF to_regclass('public.notifications') IS NOT NULL THEN
    ALTER TABLE public.notifications
      ADD COLUMN IF NOT EXISTS event_type TEXT,
      ADD COLUMN IF NOT EXISTS event_id TEXT,
      ADD COLUMN IF NOT EXISTS sender_id UUID,
      ADD COLUMN IF NOT EXISTS dedupe_key TEXT;

    CREATE UNIQUE INDEX IF NOT EXISTS idx_notifications_dedupe_key
      ON public.notifications (dedupe_key)
      WHERE dedupe_key IS NOT NULL;
  END IF;

  IF to_regclass('public.user_notifications') IS NOT NULL THEN
    DELETE FROM public.user_notifications a
    USING public.user_notifications b
    WHERE a.ctid < b.ctid
      AND a.notification_id = b.notification_id
      AND a.user_id = b.user_id;

    CREATE UNIQUE INDEX IF NOT EXISTS idx_user_notifications_unique_pair
      ON public.user_notifications (notification_id, user_id);
  END IF;
END $$;

-- 15d. Rate-limiting bucket table & service_role RPC
CREATE TABLE IF NOT EXISTS public.notification_rate_limits (
  user_id UUID NOT NULL,
  action_key TEXT NOT NULL,
  window_start TIMESTAMPTZ NOT NULL,
  request_count INTEGER NOT NULL DEFAULT 1,
  PRIMARY KEY (user_id, action_key, window_start)
);

REVOKE ALL ON TABLE public.notification_rate_limits FROM PUBLIC, anon, authenticated;
ALTER TABLE public.notification_rate_limits ENABLE ROW LEVEL SECURITY;

CREATE OR REPLACE FUNCTION public.consume_notification_rate_limit(
  p_user_id UUID,
  p_action_key TEXT,
  p_window_seconds INTEGER,
  p_max_requests INTEGER
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_epoch BIGINT;
  v_window_start TIMESTAMPTZ;
  v_count INTEGER;
BEGIN
  IF NOT public.is_trusted_db_bypass() THEN
    RAISE EXCEPTION 'Only backend service role may consume notification rate limits' USING ERRCODE = '42501';
  END IF;

  IF p_user_id IS NULL OR p_window_seconds <= 0 OR p_max_requests <= 0 THEN
    RETURN false;
  END IF;

  v_epoch := floor(extract(epoch FROM now()) / p_window_seconds)::BIGINT * p_window_seconds;
  v_window_start := to_timestamp(v_epoch);

  INSERT INTO public.notification_rate_limits (user_id, action_key, window_start, request_count)
  VALUES (p_user_id, p_action_key, v_window_start, 1)
  ON CONFLICT (user_id, action_key, window_start)
  DO UPDATE SET request_count = public.notification_rate_limits.request_count + 1
  RETURNING request_count INTO v_count;

  -- Probabilistic cleanup of stale buckets (> 7 days old)
  IF v_count = 1 THEN
    DELETE FROM public.notification_rate_limits
    WHERE window_start < now() - interval '7 days';
  END IF;

  RETURN v_count <= p_max_requests;
END;
$$;

REVOKE ALL ON FUNCTION public.consume_notification_rate_limit(UUID, TEXT, INTEGER, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.consume_notification_rate_limit(UUID, TEXT, INTEGER, INTEGER) TO service_role;

-- 15e. Admin Audit Logs (immutable from client; readable only by platform admins)
CREATE TABLE IF NOT EXISTS public.admin_audit_logs (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  actor_id UUID NOT NULL,
  actor_roles TEXT[],
  action TEXT NOT NULL,
  target_type TEXT,
  target_count INTEGER,
  notification_id UUID,
  title TEXT,
  action_url TEXT,
  metadata JSONB,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_admin_audit_logs_created_at
  ON public.admin_audit_logs (created_at DESC);

REVOKE ALL ON TABLE public.admin_audit_logs FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.admin_audit_logs TO authenticated;

DO $$
DECLARE pol record;
BEGIN
  ALTER TABLE public.admin_audit_logs ENABLE ROW LEVEL SECURITY;
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'admin_audit_logs'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.admin_audit_logs', pol.policyname);
  END LOOP;

  CREATE POLICY "admin_audit_logs_select_platform_admin"
    ON public.admin_audit_logs
    FOR SELECT
    TO authenticated
    USING (public.is_platform_admin());
END $$;

-- 15f. Single-transaction atomic notification + recipient insertion + audit logging RPC
CREATE OR REPLACE FUNCTION public.create_notification_atomic(
  p_title TEXT,
  p_message TEXT,
  p_action_url TEXT,
  p_target_type TEXT,
  p_target_user_ids TEXT[],
  p_recipient_user_ids UUID[],
  p_event_type TEXT,
  p_event_id TEXT,
  p_sender_id UUID,
  p_dedupe_key TEXT DEFAULT NULL,
  p_audit_actor_roles TEXT[] DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_existing_id UUID;
  v_notification_id UUID;
  v_inserted_count INTEGER := 0;
BEGIN
  IF NOT public.is_trusted_db_bypass() THEN
    RAISE EXCEPTION 'Only backend service role may execute create_notification_atomic' USING ERRCODE = '42501';
  END IF;

  IF p_dedupe_key IS NOT NULL THEN
    SELECT id INTO v_existing_id
    FROM public.notifications
    WHERE dedupe_key = p_dedupe_key
    LIMIT 1;

    IF v_existing_id IS NOT NULL THEN
      RETURN jsonb_build_object(
        'notification_id', v_existing_id,
        'inserted_count', COALESCE(array_length(p_recipient_user_ids, 1), 0),
        'deduplicated', true
      );
    END IF;
  END IF;

  INSERT INTO public.notifications (
    title, message, original_message, action_url, target_type, target_user_ids,
    event_type, event_id, sender_id, dedupe_key
  ) VALUES (
    p_title, p_message, p_message, p_action_url, p_target_type, p_target_user_ids,
    p_event_type, p_event_id, p_sender_id, p_dedupe_key
  )
  RETURNING id INTO v_notification_id;

  IF p_recipient_user_ids IS NOT NULL AND array_length(p_recipient_user_ids, 1) > 0 THEN
    INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
    SELECT DISTINCT uid, v_notification_id, false, p_message
    FROM unnest(p_recipient_user_ids) AS uid
    ON CONFLICT (notification_id, user_id) DO NOTHING;

    GET DIAGNOSTICS v_inserted_count = ROW_COUNT;
  END IF;

  IF p_audit_actor_roles IS NOT NULL THEN
    INSERT INTO public.admin_audit_logs (
      actor_id, actor_roles, action, target_type, target_count,
      notification_id, title, action_url, metadata
    ) VALUES (
      p_sender_id,
      p_audit_actor_roles,
      p_event_type,
      p_target_type,
      v_inserted_count,
      v_notification_id,
      p_title,
      p_action_url,
      jsonb_build_object('status', 'delivered', 'atomic', true)
    );
  END IF;

  RETURN jsonb_build_object(
    'notification_id', v_notification_id,
    'inserted_count', v_inserted_count,
    'deduplicated', false
  );
END;
$$;

REVOKE ALL ON FUNCTION public.create_notification_atomic(
  TEXT, TEXT, TEXT, TEXT, TEXT[], UUID[], TEXT, TEXT, UUID, TEXT, TEXT[]
) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.create_notification_atomic(
  TEXT, TEXT, TEXT, TEXT, TEXT[], UUID[], TEXT, TEXT, UUID, TEXT, TEXT[]
) TO service_role;

-- Refresh PostgREST schema cache so newly created tables/views/RPCs are immediately visible
NOTIFY pgrst, 'reload schema';

COMMIT;
