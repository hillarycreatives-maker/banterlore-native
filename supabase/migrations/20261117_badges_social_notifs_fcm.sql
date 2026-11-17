-- =============================================================================
-- BanterLore Migration: Verification Badges RLS & Sync, Social Follows Fix,
-- Group Privacy Column, True FCM Push Token Store, Granular Notification Mutes,
-- Grouped Likes/Comments/Replies Notifications, Automatic Social/Friend
-- Activity Triggers, and Dynamic User-Relative Trending & Suggestion Engine
-- =============================================================================

BEGIN;

-- ---------------------------------------------------------------------------
-- 1. Verification Badges: Ensure RLS + Profile Sync + Admin RPC
-- ---------------------------------------------------------------------------
DO $$
BEGIN
  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    ALTER TABLE public.verification_badges ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "Public can view verification badges" ON public.verification_badges;
    DROP POLICY IF EXISTS "verification_badges_select_public" ON public.verification_badges;
    CREATE POLICY "verification_badges_select_public"
      ON public.verification_badges FOR SELECT
      TO anon, authenticated
      USING (true);

    DROP POLICY IF EXISTS "Admins manage verification badges" ON public.verification_badges;
    DROP POLICY IF EXISTS "verification_badges_admin_manage" ON public.verification_badges;
    CREATE POLICY "verification_badges_admin_manage"
      ON public.verification_badges FOR ALL
      TO authenticated
      USING (public.is_platform_admin())
      WITH CHECK (public.is_platform_admin());

    GRANT SELECT ON public.verification_badges TO anon, authenticated;
    GRANT INSERT, UPDATE, DELETE ON public.verification_badges TO authenticated;
  END IF;
END
$$;

CREATE OR REPLACE FUNCTION public.sync_profile_is_verified_from_badges()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_target uuid;
  v_still_verified boolean;
BEGIN
  v_target := COALESCE(NEW.user_id, OLD.user_id);
  IF v_target IS NULL THEN
    RETURN COALESCE(NEW, OLD);
  END IF;

  SELECT EXISTS (
    SELECT 1
    FROM public.verification_badges vb
    WHERE vb.user_id = v_target
       OR vb.user_id IN (SELECT p.id FROM public.profiles p WHERE p.user_id = v_target)
       OR vb.user_id IN (SELECT p.user_id FROM public.profiles p WHERE p.id = v_target)
  ) INTO v_still_verified;

  UPDATE public.profiles
  SET is_verified = v_still_verified
  WHERE user_id = v_target OR id = v_target;

  RETURN COALESCE(NEW, OLD);
END;
$$;

DO $$
BEGIN
  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_sync_profile_is_verified ON public.verification_badges;
    CREATE TRIGGER trg_sync_profile_is_verified
      AFTER INSERT OR UPDATE OR DELETE ON public.verification_badges
      FOR EACH ROW
      EXECUTE FUNCTION public.sync_profile_is_verified_from_badges();
  END IF;
END
$$;

-- Atomic admin RPC so badge granting/revoking never fails due to profile trigger
-- or user_id vs profiles.id mismatch
CREATE OR REPLACE FUNCTION public.admin_set_verification_badge(
  p_target_user_id uuid,
  p_grant boolean DEFAULT true,
  p_badge_type text DEFAULT 'verified'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_canonical_user_id uuid;
  v_profile_id uuid;
  v_badge_type text;
BEGIN
  IF NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE = '42501';
  END IF;

  IF p_target_user_id IS NULL THEN
    RAISE EXCEPTION 'Target user id is required' USING ERRCODE = '22023';
  END IF;

  SELECT p.user_id, p.id
  INTO v_canonical_user_id, v_profile_id
  FROM public.profiles p
  WHERE p.user_id = p_target_user_id OR p.id = p_target_user_id
  LIMIT 1;

  v_canonical_user_id := COALESCE(v_canonical_user_id, p_target_user_id);
  v_badge_type := COALESCE(NULLIF(trim(p_badge_type), ''), 'verified');

  IF p_grant THEN
    DELETE FROM public.verification_badges
    WHERE user_id = v_canonical_user_id
       OR (v_profile_id IS NOT NULL AND user_id = v_profile_id);

    INSERT INTO public.verification_badges (user_id, badge_type, granted_by, granted_at)
    VALUES (v_canonical_user_id, v_badge_type, auth.uid(), now())
    ON CONFLICT (user_id) DO UPDATE
      SET badge_type = EXCLUDED.badge_type,
          granted_by = EXCLUDED.granted_by,
          granted_at = EXCLUDED.granted_at;

    UPDATE public.profiles
    SET is_verified = true
    WHERE user_id = v_canonical_user_id
       OR (v_profile_id IS NOT NULL AND id = v_profile_id);
  ELSE
    DELETE FROM public.verification_badges
    WHERE user_id = v_canonical_user_id
       OR (v_profile_id IS NOT NULL AND user_id = v_profile_id);

    UPDATE public.profiles
    SET is_verified = false
    WHERE user_id = v_canonical_user_id
       OR (v_profile_id IS NOT NULL AND id = v_profile_id);
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'user_id', v_canonical_user_id,
    'profile_id', v_profile_id,
    'is_verified', p_grant,
    'badge_type', v_badge_type
  );
END;
$$;

REVOKE ALL ON FUNCTION public.admin_set_verification_badge(uuid, boolean, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.admin_set_verification_badge(uuid, boolean, text) TO authenticated;

-- ---------------------------------------------------------------------------
-- 2. Follows: Ensure canonical ID normalization & reliable counts
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.normalize_follow_ids()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_follower uuid;
  v_following uuid;
BEGIN
  SELECT p.user_id INTO v_follower FROM public.profiles p WHERE p.user_id = NEW.follower_id OR p.id = NEW.follower_id LIMIT 1;
  SELECT p.user_id INTO v_following FROM public.profiles p WHERE p.user_id = NEW.following_id OR p.id = NEW.following_id LIMIT 1;
  IF v_follower IS NOT NULL THEN
    NEW.follower_id := v_follower;
  END IF;
  IF v_following IS NOT NULL THEN
    NEW.following_id := v_following;
  END IF;
  RETURN NEW;
END;
$$;

DO $$
BEGIN
  IF to_regclass('public.follows') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_normalize_follow_ids ON public.follows;
    CREATE TRIGGER trg_normalize_follow_ids
      BEFORE INSERT ON public.follows
      FOR EACH ROW
      EXECUTE FUNCTION public.normalize_follow_ids();
  END IF;
END
$$;

-- ---------------------------------------------------------------------------
-- 3. Groups: Ensure is_private column exists for Private Groups tab
-- ---------------------------------------------------------------------------
DO $$
BEGIN
  IF to_regclass('public.groups') IS NOT NULL THEN
    ALTER TABLE public.groups ADD COLUMN IF NOT EXISTS is_private boolean NOT NULL DEFAULT false;
  END IF;
END
$$;

-- ---------------------------------------------------------------------------
-- 4. FCM Device Tokens for True Background Push Notifications + Multi-Account Info
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_fcm_tokens (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  fcm_token text NOT NULL,
  platform text NOT NULL DEFAULT 'android',
  account_email text,
  account_handle text,
  account_name text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, fcm_token)
);

CREATE INDEX IF NOT EXISTS idx_user_fcm_tokens_user ON public.user_fcm_tokens (user_id);
CREATE INDEX IF NOT EXISTS idx_user_fcm_tokens_token ON public.user_fcm_tokens (fcm_token);

ALTER TABLE public.user_fcm_tokens ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "user_fcm_tokens_select_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_select_own"
  ON public.user_fcm_tokens FOR SELECT
  TO authenticated
  USING (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_fcm_tokens_insert_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_insert_own"
  ON public.user_fcm_tokens FOR INSERT
  TO authenticated
  WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_fcm_tokens_update_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_update_own"
  ON public.user_fcm_tokens FOR UPDATE
  TO authenticated
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_fcm_tokens_delete_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_delete_own"
  ON public.user_fcm_tokens FOR DELETE
  TO authenticated
  USING (auth.uid() = user_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON public.user_fcm_tokens TO authenticated;

CREATE OR REPLACE FUNCTION public.upsert_user_fcm_token(
  p_fcm_token text,
  p_email text DEFAULT NULL,
  p_handle text DEFAULT NULL,
  p_display_name text DEFAULT NULL
)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid;
BEGIN
  v_uid := auth.uid();
  IF v_uid IS NULL OR NULLIF(trim(COALESCE(p_fcm_token, '')), '') IS NULL THEN
    RETURN;
  END IF;

  INSERT INTO public.user_fcm_tokens (
    user_id,
    fcm_token,
    platform,
    account_email,
    account_handle,
    account_name,
    updated_at
  )
  VALUES (
    v_uid,
    trim(p_fcm_token),
    'android',
    NULLIF(trim(COALESCE(p_email, '')), ''),
    NULLIF(trim(COALESCE(p_handle, '')), ''),
    NULLIF(trim(COALESCE(p_display_name, '')), ''),
    now()
  )
  ON CONFLICT (user_id, fcm_token) DO UPDATE
    SET account_email = COALESCE(NULLIF(trim(EXCLUDED.account_email), ''), public.user_fcm_tokens.account_email),
        account_handle = COALESCE(NULLIF(trim(EXCLUDED.account_handle), ''), public.user_fcm_tokens.account_handle),
        account_name = COALESCE(NULLIF(trim(EXCLUDED.account_name), ''), public.user_fcm_tokens.account_name),
        updated_at = now();
END;
$$;

REVOKE ALL ON FUNCTION public.upsert_user_fcm_token(text, text, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.upsert_user_fcm_token(text, text, text, text) TO authenticated;

CREATE OR REPLACE FUNCTION public.remove_user_fcm_token(p_fcm_token text)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF auth.uid() IS NULL OR NULLIF(trim(COALESCE(p_fcm_token, '')), '') IS NULL THEN
    RETURN;
  END IF;
  DELETE FROM public.user_fcm_tokens
  WHERE user_id = auth.uid()
    AND fcm_token = trim(p_fcm_token);
END;
$$;

REVOKE ALL ON FUNCTION public.remove_user_fcm_token(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.remove_user_fcm_token(text) TO authenticated;

-- ---------------------------------------------------------------------------
-- 4B. Granular Notification Mutes (per post, comment, creator/user, or category)
--     & Grouped Actor List Formatter ("Name1, Name2, Name3 and 80 others")
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_notification_mutes (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  mute_type text NOT NULL CHECK (mute_type IN ('post', 'user', 'comment', 'category', 'notification')),
  target_id text NOT NULL,
  reason text,
  label text,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, mute_type, target_id)
);

ALTER TABLE public.user_notification_mutes ADD COLUMN IF NOT EXISTS reason text;
ALTER TABLE public.user_notification_mutes ADD COLUMN IF NOT EXISTS label text;

CREATE INDEX IF NOT EXISTS idx_user_notification_mutes_user ON public.user_notification_mutes (user_id);
CREATE INDEX IF NOT EXISTS idx_user_notification_mutes_lookup ON public.user_notification_mutes (user_id, mute_type, target_id);

ALTER TABLE public.user_notification_mutes ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "user_notification_mutes_select_own" ON public.user_notification_mutes;
CREATE POLICY "user_notification_mutes_select_own"
  ON public.user_notification_mutes FOR SELECT
  TO authenticated
  USING (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_notification_mutes_insert_own" ON public.user_notification_mutes;
CREATE POLICY "user_notification_mutes_insert_own"
  ON public.user_notification_mutes FOR INSERT
  TO authenticated
  WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_notification_mutes_update_own" ON public.user_notification_mutes;
CREATE POLICY "user_notification_mutes_update_own"
  ON public.user_notification_mutes FOR UPDATE
  TO authenticated
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_notification_mutes_delete_own" ON public.user_notification_mutes;
CREATE POLICY "user_notification_mutes_delete_own"
  ON public.user_notification_mutes FOR DELETE
  TO authenticated
  USING (auth.uid() = user_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON public.user_notification_mutes TO authenticated;

CREATE OR REPLACE FUNCTION public.is_notification_muted(
  p_user_id uuid,
  p_category text DEFAULT NULL,
  p_actor_id uuid DEFAULT NULL,
  p_post_id text DEFAULT NULL,
  p_comment_id text DEFAULT NULL
)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF p_user_id IS NULL THEN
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

GRANT EXECUTE ON FUNCTION public.is_notification_muted(uuid, text, uuid, text, text) TO anon, authenticated;

DROP FUNCTION IF EXISTS public.mute_notification_target(text, text, text);
CREATE OR REPLACE FUNCTION public.mute_notification_target(
  p_mute_type text,
  p_target_id text,
  p_reason text DEFAULT NULL,
  p_label text DEFAULT NULL
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid;
  v_type text;
  v_target text;
  v_desc text;
BEGIN
  v_uid := auth.uid();
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  v_type := lower(trim(COALESCE(p_mute_type, '')));
  v_target := trim(COALESCE(p_target_id, ''));
  v_desc := NULLIF(trim(COALESCE(p_reason, p_label, '')), '');
  IF v_type NOT IN ('post', 'user', 'comment', 'category', 'notification') OR v_target = '' THEN
    RAISE EXCEPTION 'Invalid mute type or target' USING ERRCODE = '22023';
  END IF;

  INSERT INTO public.user_notification_mutes (user_id, mute_type, target_id, reason, label, created_at)
  VALUES (v_uid, v_type, v_target, v_desc, v_desc, now())
  ON CONFLICT (user_id, mute_type, target_id) DO UPDATE
    SET reason = COALESCE(EXCLUDED.reason, public.user_notification_mutes.reason, public.user_notification_mutes.label),
        label = COALESCE(EXCLUDED.label, public.user_notification_mutes.label, public.user_notification_mutes.reason),
        created_at = now();

  RETURN jsonb_build_object('success', true, 'mute_type', v_type, 'target_id', v_target, 'reason', v_desc);
END;
$$;

REVOKE ALL ON FUNCTION public.mute_notification_target(text, text, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.mute_notification_target(text, text, text, text) TO authenticated;

CREATE OR REPLACE FUNCTION public.unmute_notification_target(
  p_mute_type text,
  p_target_id text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid;
BEGIN
  v_uid := auth.uid();
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  DELETE FROM public.user_notification_mutes
  WHERE user_id = v_uid
    AND mute_type = lower(trim(COALESCE(p_mute_type, '')))
    AND target_id = trim(COALESCE(p_target_id, ''));

  RETURN jsonb_build_object('success', true);
END;
$$;

REVOKE ALL ON FUNCTION public.unmute_notification_target(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.unmute_notification_target(text, text) TO authenticated;

CREATE OR REPLACE FUNCTION public.get_user_notification_mutes()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid;
  v_rows jsonb;
BEGIN
  v_uid := auth.uid();
  IF v_uid IS NULL THEN
    RETURN '[]'::jsonb;
  END IF;

  SELECT COALESCE(jsonb_agg(row_to_json(m)), '[]'::jsonb)
  INTO v_rows
  FROM (
    SELECT
      id,
      mute_type,
      target_id,
      COALESCE(reason, label) AS reason,
      COALESCE(label, reason) AS label,
      created_at
    FROM public.user_notification_mutes
    WHERE user_id = v_uid
    ORDER BY created_at DESC
  ) m;

  RETURN v_rows;
END;
$$;

REVOKE ALL ON FUNCTION public.get_user_notification_mutes() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_user_notification_mutes() TO authenticated;

-- Helper to format grouped actors:
-- 1: "hillarycreatives"
-- 2: "hillarycreatives and Vinny Karanja"
-- 3: "hillarycreatives, Vinny Karanja and Mark Musa"
-- 4+: "hillarycreatives, Vinny Karanja, Mark Musa and 80 others"
CREATE OR REPLACE FUNCTION public.format_grouped_actors(
  p_names text[],
  p_total_count integer DEFAULT NULL
)
RETURNS text
LANGUAGE plpgsql
IMMUTABLE
AS $$
DECLARE
  v_len integer;
  v_total integer;
  v_rem integer;
BEGIN
  v_len := COALESCE(array_length(p_names, 1), 0);
  IF v_len = 0 THEN
    RETURN 'Someone';
  END IF;
  v_total := GREATEST(v_len, COALESCE(p_total_count, v_len));

  IF v_total = 1 THEN
    RETURN p_names[1];
  ELSIF v_total = 2 THEN
    IF v_len >= 2 THEN
      RETURN p_names[1] || ' and ' || p_names[2];
    ELSE
      RETURN p_names[1] || ' and 1 other';
    END IF;
  ELSIF v_total = 3 THEN
    IF v_len >= 3 THEN
      RETURN p_names[1] || ', ' || p_names[2] || ' and ' || p_names[3];
    ELSIF v_len = 2 THEN
      RETURN p_names[1] || ', ' || p_names[2] || ' and 1 other';
    ELSE
      RETURN p_names[1] || ' and 2 others';
    END IF;
  ELSE
    IF v_len >= 3 THEN
      v_rem := v_total - 3;
      RETURN p_names[1] || ', ' || p_names[2] || ', ' || p_names[3] || ' and ' || v_rem::text || CASE WHEN v_rem = 1 THEN ' other' ELSE ' others' END;
    ELSIF v_len = 2 THEN
      v_rem := v_total - 2;
      RETURN p_names[1] || ', ' || p_names[2] || ' and ' || v_rem::text || CASE WHEN v_rem = 1 THEN ' other' ELSE ' others' END;
    ELSE
      v_rem := v_total - 1;
      RETURN p_names[1] || ' and ' || v_rem::text || CASE WHEN v_rem = 1 THEN ' other' ELSE ' others' END;
    END IF;
  END IF;
END;
$$;

GRANT EXECUTE ON FUNCTION public.format_grouped_actors(text[], integer) TO anon, authenticated;

-- ---------------------------------------------------------------------------
-- 5. Automatic Friend / Follower Activity Triggers (New Post & New Song)
--    + Grouped Likes, Comment Likes, Comments & Replies Triggers
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.notify_followers_on_new_post()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_author_uid uuid;
  v_author_pid uuid;
  v_author_name text;
  v_snippet text;
  v_title text;
  v_msg text;
  v_action_url text;
  v_dedupe text;
  v_notif_id uuid;
  v_follower_ids uuid[];
BEGIN
  SELECT p.user_id, p.id, COALESCE(NULLIF(trim(p.display_name), ''), NULLIF(trim(p.username), ''), 'A creator you follow')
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

  v_snippet := left(trim(COALESCE(NEW.caption, '')), 90);
  v_title := v_author_name || ' shared a new post';
  IF v_snippet <> '' THEN
    v_msg := v_author_name || ' posted on BanterLore: "' || v_snippet || '"';
  ELSE
    v_msg := v_author_name || ' just shared a new post on BanterLore. Tap to watch.';
  END IF;
  v_action_url := '/post/' || NEW.id::text || '?actor=' || v_author_uid::text;
  v_dedupe := 'friend_post:' || NEW.id::text;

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
  IF to_regclass('public.user_posts') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_followers_on_new_post ON public.user_posts;
    CREATE TRIGGER trg_notify_followers_on_new_post
      AFTER INSERT ON public.user_posts
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_followers_on_new_post();
  END IF;
END
$$;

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
  IF COALESCE(NEW.is_active, true) = false THEN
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
      AFTER INSERT ON public.posted_songs
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_followers_on_new_song();
  END IF;
END
$$;

-- ---------------------------------------------------------------------------
-- 6. Dynamic User-Relative Trending & Unwatched Social Recommendation Engine
--    Calculates trending posts, public groups, hashtags, and search topics
--    relative to the actual number of users on BanterLore, and filters out
--    already-watched posts for notifications.
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.get_dynamic_trending_bundle(
  p_viewer_id uuid DEFAULT NULL,
  p_exclude_post_ids uuid[] DEFAULT ARRAY[]::uuid[]
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid;
  v_pid uuid;
  v_total_users integer;
  v_trending_posts jsonb := '[]'::jsonb;
  v_unwatched_posts jsonb := '[]'::jsonb;
  v_trending_groups jsonb := '[]'::jsonb;
  v_trending_hashtags jsonb := '[]'::jsonb;
  v_trending_searches jsonb := '[]'::jsonb;
BEGIN
  v_uid := COALESCE(p_viewer_id, auth.uid());
  IF v_uid IS NOT NULL THEN
    SELECT p.user_id, p.id INTO v_uid, v_pid
    FROM public.profiles p
    WHERE p.user_id = v_uid OR p.id = v_uid
    LIMIT 1;
  END IF;

  SELECT GREATEST(count(*)::integer, 1) INTO v_total_users FROM public.profiles;

  -- A. Trending Posts (scored relative to v_total_users + recency)
  WITH post_metrics AS (
    SELECT
      up.id,
      COALESCE(pr.user_id, up.user_id) AS user_id,
      COALESCE(NULLIF(trim(pr.display_name), ''), NULLIF(trim(pr.username), ''), 'BanterLore Creator') AS display_name,
      pr.username,
      pr.avatar_url,
      COALESCE(pr.is_verified, false) AS is_verified,
      up.post_type,
      up.caption,
      up.media_url,
      up.media_urls,
      up.thumbnail_url,
      up.bg_color,
      up.created_at,
      GREATEST(COALESCE(up.likes_count, 0), (SELECT count(*)::int FROM public.reactions r WHERE r.content_id = up.id)) AS likes_cnt,
      GREATEST(COALESCE(up.comments_count, 0), (SELECT count(*)::int FROM public.comments c WHERE c.post_id = up.id OR c.media_id = up.id)) AS comments_cnt,
      COALESCE(up.shares_count, 0) AS shares_cnt,
      GREATEST(COALESCE(up.views_count, 0), (SELECT count(*)::int FROM public.post_views pv WHERE pv.post_id = up.id)) AS views_cnt,
      CASE
        WHEN v_uid IS NULL THEN false
        WHEN up.user_id = v_uid OR (v_pid IS NOT NULL AND up.user_id = v_pid) THEN true
        WHEN p_exclude_post_ids IS NOT NULL AND up.id = ANY(p_exclude_post_ids) THEN true
        WHEN EXISTS (
          SELECT 1 FROM public.post_views pv
          WHERE pv.post_id = up.id
            AND (pv.viewer_id = v_uid OR (v_pid IS NOT NULL AND pv.viewer_id = v_pid))
        ) THEN true
        WHEN EXISTS (
          SELECT 1 FROM public.reactions rx
          WHERE rx.content_id = up.id
            AND (rx.user_id = v_uid OR (v_pid IS NOT NULL AND rx.user_id = v_pid))
        ) THEN true
        ELSE false
      END AS is_watched
    FROM public.user_posts up
    LEFT JOIN public.profiles pr ON pr.user_id = up.user_id OR pr.id = up.user_id
    WHERE COALESCE(up.moderation_status, 'approved') <> 'deleted'
      AND COALESCE(up.caption, '') <> '[deleted]'
    ORDER BY up.created_at DESC
    LIMIT 120
  ),
  scored_posts AS (
    SELECT
      pm.*,
      ROUND(
        (
          ((pm.likes_cnt * 3.0 + pm.comments_cnt * 4.0 + pm.shares_cnt * 5.0 + pm.views_cnt * 1.0 + 1.5) / v_total_users::numeric)
          * (1.0 + 36.0 / GREATEST(EXTRACT(EPOCH FROM (now() - pm.created_at)) / 3600.0, 1.0))
        )::numeric,
        4
      ) AS trend_score
    FROM post_metrics pm
  )
    SELECT
      COALESCE((
        SELECT jsonb_agg(row_to_json(t))
        FROM (
          SELECT *, is_watched AS watched FROM scored_posts
          ORDER BY is_watched ASC, trend_score DESC, created_at DESC
          LIMIT 12
        ) t
      ), '[]'::jsonb),
      COALESCE((
        SELECT jsonb_agg(row_to_json(u))
        FROM (
          SELECT *, is_watched AS watched FROM scored_posts
          WHERE is_watched = false
          ORDER BY trend_score DESC, created_at DESC
          LIMIT 8
        ) u
      ), '[]'::jsonb)
    INTO v_trending_posts, v_unwatched_posts;

  -- B. Trending Public Groups (relative to v_total_users)
  IF to_regclass('public.groups') IS NOT NULL THEN
    SELECT COALESCE(jsonb_agg(row_to_json(g_row)), '[]'::jsonb)
    INTO v_trending_groups
    FROM (
      SELECT
        g.id,
        g.name,
        g.description,
        g.avatar_url,
        COALESCE(g.is_private, false) AS is_private,
        (SELECT count(*)::int FROM public.group_members gm WHERE gm.group_id = g.id) AS member_count,
        (SELECT count(*)::int FROM public.group_members gm WHERE gm.group_id = g.id) AS members_count,
        ROUND(
          ((SELECT count(*)::numeric FROM public.group_members gm WHERE gm.group_id = g.id) + 1.0)
          / v_total_users::numeric,
          4
        ) AS relative_popularity,
        CASE
          WHEN v_uid IS NULL THEN false
          ELSE EXISTS (
            SELECT 1 FROM public.group_members gm
            WHERE gm.group_id = g.id
              AND (gm.user_id = v_uid OR (v_pid IS NOT NULL AND gm.user_id = v_pid))
          )
        END AS is_member
      FROM public.groups g
      WHERE COALESCE(g.is_private, false) = false
      ORDER BY member_count DESC, g.created_at DESC
      LIMIT 8
    ) g_row;
  END IF;

  -- C. Trending Hashtags (combines hashtags table + live #tags from posts)
  WITH extracted_tags AS (
    SELECT lower((regexp_matches(COALESCE(up.caption, ''), '#([a-zA-Z0-9_]{2,30})', 'g'))[1]) AS tag_name
    FROM public.user_posts up
    WHERE COALESCE(up.moderation_status, 'approved') <> 'deleted'
  ),
  tag_counts AS (
    SELECT tag_name AS name, count(*)::int AS use_count
    FROM extracted_tags
    WHERE tag_name IS NOT NULL AND tag_name <> ''
    GROUP BY tag_name
  )
  SELECT COALESCE(jsonb_agg(row_to_json(ht)), '[]'::jsonb)
  INTO v_trending_hashtags
  FROM (
    SELECT name, GREATEST(MAX(use_count), 1) AS use_count
    FROM (
      SELECT tc.name, tc.use_count FROM tag_counts tc
      UNION ALL
      SELECT lower(h.name) AS name, COALESCE(h.use_count, 1)::int AS use_count
      FROM public.hashtags h
      WHERE h.name IS NOT NULL AND trim(h.name) <> ''
    ) combined
    GROUP BY name
    ORDER BY use_count DESC, name ASC
    LIMIT 10
  ) ht;

  -- D. Trending Searches (combines trending_searches + top active post/creator keywords)
  SELECT COALESCE(jsonb_agg(row_to_json(ts)), '[]'::jsonb)
  INTO v_trending_searches
  FROM (
    SELECT term, GREATEST(MAX(cnt), 1) AS count
    FROM (
      SELECT lower(trim(s.term)) AS term, COALESCE(s.count, 1)::int AS cnt
      FROM public.trending_searches s
      WHERE s.term IS NOT NULL AND length(trim(s.term)) >= 2
      UNION ALL
      SELECT COALESCE(NULLIF(trim(p.display_name), ''), p.username) AS term, 2 AS cnt
      FROM public.profiles p
      WHERE COALESCE(NULLIF(trim(p.display_name), ''), p.username) IS NOT NULL
      LIMIT 6
    ) combined_s
    WHERE term IS NOT NULL AND trim(term) <> ''
    GROUP BY term
    ORDER BY count DESC, term ASC
    LIMIT 8
  ) ts;

  RETURN jsonb_build_object(
    'total_users', v_total_users,
    'posts', v_trending_posts,
    'trending_posts', v_trending_posts,
    'unwatched_trending_posts', v_unwatched_posts,
    'groups', v_trending_groups,
    'trending_groups', v_trending_groups,
    'hashtags', v_trending_hashtags,
    'trending_hashtags', v_trending_hashtags,
    'searches', v_trending_searches,
    'trending_searches', v_trending_searches
  );
END;
$$;

GRANT EXECUTE ON FUNCTION public.get_dynamic_trending_bundle(uuid, uuid[]) TO anon, authenticated;

-- ---------------------------------------------------------------------------
-- 7. Personal Social Media Pulse RPC:
--    Generates deduplicated Alert Center rows (user_notifications) for:
--      1. Unwatched Trending Post (scaled to total platform users)
--      2. Friend Activity on Unwatched Posts
--      3. Trending Public Group or Creator Suggestion
--      4. Daily Banter Highlight ("Time for a Laugh on BanterLore", emoji-free)
--    Respects granular mutes (public.user_notification_mutes) and returns
--    newly created alerts so client/Edge Function can also fire push!
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.sync_personal_social_alerts(
  p_watched_post_ids uuid[] DEFAULT ARRAY[]::uuid[]
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid;
  v_pid uuid;
  v_total_users integer;
  v_created_alerts jsonb := '[]'::jsonb;
  v_post record;
  v_friend_post record;
  v_group record;
  v_notif_id uuid;
  v_dedupe text;
  v_title text;
  v_msg text;
  v_url text;
  v_today text;
  v_recent_auto_count integer;
BEGIN
  v_uid := auth.uid();
  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('generated', 0, 'created', '[]'::jsonb);
  END IF;

  SELECT p.user_id, p.id INTO v_uid, v_pid
  FROM public.profiles p
  WHERE p.user_id = v_uid OR p.id = v_uid
  LIMIT 1;

  v_uid := COALESCE(v_uid, auth.uid());
  SELECT GREATEST(count(*)::integer, 1) INTO v_total_users FROM public.profiles;
  v_today := to_char(now() AT TIME ZONE 'UTC', 'YYYY-MM-DD');

  -- Avoid flooding if we already generated automated discovery alerts in the last 3 hours
  SELECT count(*)::int INTO v_recent_auto_count
  FROM public.user_notifications un
  JOIN public.notifications n ON n.id = un.notification_id
  WHERE un.user_id = v_uid
    AND n.event_type IN ('trend_alert', 'suggestion', 'daily_highlight')
    AND un.created_at > now() - interval '3 hours';

  -- 1. Unwatched Trending Post Alert (relative to v_total_users, strictly unwatched & unmuted)
  IF v_recent_auto_count < 2 AND NOT public.is_notification_muted(v_uid, 'trend', NULL, NULL, NULL) THEN
    SELECT
      up.id,
      COALESCE(pr.user_id, up.user_id) AS author_uid,
      COALESCE(NULLIF(trim(pr.display_name), ''), NULLIF(trim(pr.username), ''), 'A creator') AS author_name,
      left(trim(COALESCE(up.caption, '')), 85) AS snippet,
      (
        ((GREATEST(COALESCE(up.likes_count, 0), (SELECT count(*)::int FROM public.reactions r WHERE r.content_id = up.id)) * 3.0
          + GREATEST(COALESCE(up.comments_count, 0), (SELECT count(*)::int FROM public.comments c WHERE c.post_id = up.id OR c.media_id = up.id)) * 4.0
          + COALESCE(up.shares_count, 0) * 5.0
          + GREATEST(COALESCE(up.views_count, 0), (SELECT count(*)::int FROM public.post_views pv WHERE pv.post_id = up.id)) * 1.0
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
      AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))
      AND NOT public.is_notification_muted(v_uid, 'trend', COALESCE(pr.user_id, up.user_id), up.id::text, NULL)
      AND NOT EXISTS (
        SELECT 1 FROM public.post_views pv
        WHERE pv.post_id = up.id
          AND (pv.viewer_id = v_uid OR (v_pid IS NOT NULL AND pv.viewer_id = v_pid))
      )
      AND NOT EXISTS (
        SELECT 1 FROM public.reactions rx
        WHERE rx.content_id = up.id
          AND (rx.user_id = v_uid OR (v_pid IS NOT NULL AND rx.user_id = v_pid))
      )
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
        'trend_alert', v_post.id::text, v_uid, v_dedupe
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

  -- 2. Friend Activity Alert (a friend you follow liked or commented on an unwatched post)
  IF NOT public.is_notification_muted(v_uid, 'friend', NULL, NULL, NULL) THEN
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
      AND up.user_id <> v_uid
      AND (v_pid IS NULL OR up.user_id <> v_pid)
      AND COALESCE(up.moderation_status, 'approved') <> 'deleted'
      AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))
      AND NOT public.is_notification_muted(v_uid, 'friend', COALESCE(fp.user_id, rx.user_id), up.id::text, NULL)
      AND NOT EXISTS (
        SELECT 1 FROM public.post_views pv
        WHERE pv.post_id = up.id
          AND (pv.viewer_id = v_uid OR (v_pid IS NOT NULL AND pv.viewer_id = v_pid))
      )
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
      v_url := '/post/' || v_friend_post.post_id::text || '?actor=' || v_friend_post.friend_uid::text;

      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, sender_id, dedupe_key
      )
      VALUES (
        v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
        'friend_activity', v_friend_post.post_id::text, v_friend_post.friend_uid, v_dedupe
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

  -- 3. Trending Public Group Suggestion (for a public group the user hasn't joined yet)
  IF to_regclass('public.groups') IS NOT NULL
     AND v_recent_auto_count < 2
     AND NOT public.is_notification_muted(v_uid, 'suggest', NULL, NULL, NULL) THEN
    SELECT
      g.id,
      g.name,
      (SELECT count(*)::int FROM public.group_members gm WHERE gm.group_id = g.id) AS member_count
    INTO v_group
    FROM public.groups g
    WHERE COALESCE(g.is_private, false) = false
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
        'suggestion', v_group.id::text, v_uid, v_dedupe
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

  -- 4. Daily Banter Highlight ("Time for a Laugh on BanterLore" — clean, no emojis, synced to Alert Center)
  v_dedupe := 'daily_highlight:' || v_uid::text || ':' || v_today;
  IF NOT public.is_notification_muted(v_uid, 'daily_highlight', NULL, NULL, NULL)
     AND NOT EXISTS (
       SELECT 1 FROM public.notifications n WHERE n.dedupe_key = v_dedupe
     ) THEN
    v_title := 'Time for a Laugh on BanterLore';
    v_msg := 'Fresh comedy, trending stories, and creator banter you have not watched yet are waiting for you on BanterLore.';
    v_url := COALESCE('/post/' || v_post.id::text, '/');

    INSERT INTO public.notifications (
      title, message, original_message, action_url, target_type, target_user_ids,
      event_type, event_id, sender_id, dedupe_key
    )
    VALUES (
      v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
      'daily_highlight', v_post.id::text, v_uid, v_dedupe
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

COMMIT;
