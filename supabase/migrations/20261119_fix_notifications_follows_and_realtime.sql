-- =============================================================================
-- BanterLore Notifications, Follow Alerts, FCM Token Sync & Realtime Fix
-- Idempotent migration: safe to run multiple times in Supabase SQL Editor.
-- =============================================================================

-- 1. Ensure user_fcm_tokens table & upsert_user_fcm_token RPC exist
CREATE TABLE IF NOT EXISTS public.user_fcm_tokens (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL,
  fcm_token text NOT NULL,
  account_email text,
  account_handle text,
  account_name text,
  platform text NOT NULL DEFAULT 'android',
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, fcm_token)
);

CREATE INDEX IF NOT EXISTS idx_user_fcm_tokens_user ON public.user_fcm_tokens (user_id);
CREATE INDEX IF NOT EXISTS idx_user_fcm_tokens_token ON public.user_fcm_tokens (fcm_token);

ALTER TABLE public.user_fcm_tokens ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "user_fcm_tokens_select_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_select_own"
  ON public.user_fcm_tokens FOR SELECT
  USING (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_fcm_tokens_insert_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_insert_own"
  ON public.user_fcm_tokens FOR INSERT
  WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_fcm_tokens_update_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_update_own"
  ON public.user_fcm_tokens FOR UPDATE
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS "user_fcm_tokens_delete_own" ON public.user_fcm_tokens;
CREATE POLICY "user_fcm_tokens_delete_own"
  ON public.user_fcm_tokens FOR DELETE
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
  v_uid uuid := auth.uid();
  v_tok text := trim(COALESCE(p_fcm_token, ''));
BEGIN
  IF v_uid IS NULL OR v_tok = '' THEN
    RETURN;
  END IF;

  INSERT INTO public.user_fcm_tokens (
    user_id, fcm_token, account_email, account_handle, account_name, platform, updated_at
  )
  VALUES (
    v_uid,
    v_tok,
    NULLIF(trim(COALESCE(p_email, '')), ''),
    NULLIF(trim(COALESCE(p_handle, '')), ''),
    NULLIF(trim(COALESCE(p_display_name, '')), ''),
    'android',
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

-- 2. Automatic DB trigger: ALWAYS create an unread Alert Center notification when a user follows another user
CREATE OR REPLACE FUNCTION public.notify_on_new_follow()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_follower_uid uuid;
  v_following_uid uuid;
  v_actor_name text;
  v_msg text;
  v_action_url text;
  v_dedupe text;
  v_notif_id uuid;
  v_muted boolean := false;
  v_blocked boolean := false;
BEGIN
  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_follower_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.follower_id OR p.id = NEW.follower_id
  LIMIT 1;

  v_follower_uid := COALESCE(v_follower_uid, NEW.follower_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');

  SELECT p.user_id
  INTO v_following_uid
  FROM public.profiles p
  WHERE p.user_id = NEW.following_id OR p.id = NEW.following_id
  LIMIT 1;

  v_following_uid := COALESCE(v_following_uid, NEW.following_id);

  IF v_follower_uid IS NULL OR v_following_uid IS NULL OR v_follower_uid = v_following_uid THEN
    RETURN NEW;
  END IF;

  -- Skip if recipient blocked follower
  IF to_regclass('public.user_blocks') IS NOT NULL THEN
    BEGIN
      SELECT EXISTS (
        SELECT 1 FROM public.user_blocks b
        WHERE (b.blocker_id = v_following_uid AND b.blocked_id = v_follower_uid)
           OR (b.blocker_id = v_follower_uid AND b.blocked_id = v_following_uid)
      ) INTO v_blocked;
    EXCEPTION WHEN OTHERS THEN
      v_blocked := false;
    END;
    IF v_blocked THEN
      RETURN NEW;
    END IF;
  END IF;

  -- Respect notification mutes if helper function exists
  IF to_regprocedure('public.is_notification_muted(uuid,text,uuid,text,text)') IS NOT NULL THEN
    BEGIN
      v_muted := public.is_notification_muted(v_following_uid, 'follow', v_follower_uid, NULL, NULL);
    EXCEPTION WHEN OTHERS THEN
      v_muted := false;
    END;
    IF v_muted THEN
      RETURN NEW;
    END IF;
  END IF;

  v_msg := v_actor_name || ' started following you';
  v_action_url := '/user/' || v_follower_uid::text;
  -- Allow re-follows to generate a fresh unread alert instead of colliding forever
  v_dedupe := 'follow_trg:' || v_follower_uid::text || ':' || v_following_uid::text || ':' || floor(extract(epoch from now()))::bigint::text;

  INSERT INTO public.notifications (
    title,
    message,
    original_message,
    action_url,
    target_type,
    target_user_ids,
    event_type,
    event_id,
    sender_id,
    dedupe_key
  )
  VALUES (
    'New Follower',
    v_msg,
    v_msg,
    v_action_url,
    'specific',
    ARRAY[v_following_uid],
    'follow',
    v_follower_uid::text,
    v_follower_uid,
    v_dedupe
  )
  ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
  RETURNING id INTO v_notif_id;

  IF v_notif_id IS NOT NULL THEN
    INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
    VALUES (v_following_uid, v_notif_id, false, v_msg)
    ON CONFLICT (notification_id, user_id) DO UPDATE
      SET is_read = false,
          personalized_message = EXCLUDED.personalized_message,
          created_at = now();
  END IF;

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RETURN NEW;
END;
$$;

DO $$
BEGIN
  IF to_regclass('public.follows') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_on_new_follow ON public.follows;
    CREATE TRIGGER trg_notify_on_new_follow
      AFTER INSERT ON public.follows
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_on_new_follow();
  END IF;
END
$$;

-- 3. Ensure user_notifications RLS allows reading/updating/deleting rows targeted to auth.uid() OR profiles.id
DO $$
BEGIN
  IF to_regclass('public.user_notifications') IS NOT NULL THEN
    ALTER TABLE public.user_notifications ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "user_notifications_select_own_unified" ON public.user_notifications;
    CREATE POLICY "user_notifications_select_own_unified"
      ON public.user_notifications FOR SELECT
      USING (
        auth.uid() = user_id
        OR user_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
      );

    DROP POLICY IF EXISTS "user_notifications_update_own_unified" ON public.user_notifications;
    CREATE POLICY "user_notifications_update_own_unified"
      ON public.user_notifications FOR UPDATE
      USING (
        auth.uid() = user_id
        OR user_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
      )
      WITH CHECK (
        auth.uid() = user_id
        OR user_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
      );

    DROP POLICY IF EXISTS "user_notifications_delete_own_unified" ON public.user_notifications;
    CREATE POLICY "user_notifications_delete_own_unified"
      ON public.user_notifications FOR DELETE
      USING (
        auth.uid() = user_id
        OR user_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
      );
  END IF;
END
$$;

-- 4. Ensure Realtime publication includes user_notifications, notifications, direct_messages, and follows
DO $$
DECLARE
  v_tbl text;
BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    FOREACH v_tbl IN ARRAY ARRAY['user_notifications', 'notifications', 'direct_messages', 'follows'] LOOP
      IF to_regclass('public.' || v_tbl) IS NOT NULL THEN
        IF NOT EXISTS (
          SELECT 1
          FROM pg_publication_tables
          WHERE pubname = 'supabase_realtime'
            AND schemaname = 'public'
            AND tablename = v_tbl
        ) THEN
          EXECUTE format('ALTER PUBLICATION supabase_realtime ADD TABLE public.%I', v_tbl);
        END IF;
      END IF;
    END LOOP;
  END IF;
END
$$;

-- 5. Reload PostgREST schema cache
NOTIFY pgrst, 'reload schema';
