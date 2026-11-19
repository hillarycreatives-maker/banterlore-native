-- =============================================================================
-- BanterLore Complete Notifications, Social Triggers (Follow/Like/Comment/Repost),
-- DM Unread Cleanup, FCM Token Sync & Realtime Fix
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

-- 2. Type-safe helper to insert an unread social Alert Center notification
--    (handles BOTH text[] and uuid[] schemas for public.notifications.target_user_ids!)
CREATE OR REPLACE FUNCTION public.insert_social_alert(
  p_recipient_uid uuid,
  p_actor_uid uuid,
  p_event_type text,
  p_event_id text,
  p_title text,
  p_message text,
  p_action_url text,
  p_dedupe_key text
)
RETURNS uuid
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_notif_id uuid;
  v_blocked boolean := false;
  v_muted boolean := false;
  v_target_col_udt text;
BEGIN
  IF p_recipient_uid IS NULL OR p_actor_uid IS NULL OR p_recipient_uid = p_actor_uid THEN
    RETURN NULL;
  END IF;

  IF to_regclass('public.notifications') IS NULL OR to_regclass('public.user_notifications') IS NULL THEN
    RETURN NULL;
  END IF;

  -- Check both blocked_users and legacy user_blocks if present
  IF to_regclass('public.blocked_users') IS NOT NULL THEN
    BEGIN
      SELECT EXISTS (
        SELECT 1 FROM public.blocked_users b
        WHERE (b.blocker_id = p_recipient_uid AND b.blocked_id = p_actor_uid)
           OR (b.blocker_id = p_actor_uid AND b.blocked_id = p_recipient_uid)
      ) INTO v_blocked;
    EXCEPTION WHEN OTHERS THEN
      v_blocked := false;
    END;
    IF v_blocked THEN RETURN NULL; END IF;
  END IF;

  IF to_regclass('public.user_blocks') IS NOT NULL THEN
    BEGIN
      SELECT EXISTS (
        SELECT 1 FROM public.user_blocks b
        WHERE (b.blocker_id = p_recipient_uid AND b.blocked_id = p_actor_uid)
           OR (b.blocker_id = p_actor_uid AND b.blocked_id = p_recipient_uid)
      ) INTO v_blocked;
    EXCEPTION WHEN OTHERS THEN
      v_blocked := false;
    END;
    IF v_blocked THEN RETURN NULL; END IF;
  END IF;

  -- Respect user notification mutes
  IF to_regprocedure('public.is_notification_muted(uuid,text,uuid,text,text)') IS NOT NULL THEN
    BEGIN
      v_muted := public.is_notification_muted(p_recipient_uid, p_event_type, p_actor_uid, p_event_id, NULL);
    EXCEPTION WHEN OTHERS THEN
      v_muted := false;
    END;
    IF v_muted THEN RETURN NULL; END IF;
  END IF;

  -- Detect exact column type of notifications.target_user_ids (_text vs _uuid)
  SELECT a.atttypid::regtype::text
  INTO v_target_col_udt
  FROM pg_attribute a
  WHERE a.attrelid = 'public.notifications'::regclass
    AND a.attname = 'target_user_ids'
    AND NOT a.attisdropped
  LIMIT 1;

  IF v_target_col_udt = 'uuid[]' THEN
    INSERT INTO public.notifications (
      title, message, original_message, action_url, target_type, target_user_ids,
      event_type, event_id, sender_id, dedupe_key
    )
    VALUES (
      p_title, p_message, p_message, p_action_url, 'specific', ARRAY[p_recipient_uid],
      p_event_type, p_event_id, p_actor_uid, p_dedupe_key
    )
    ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
    RETURNING id INTO v_notif_id;
  ELSE
    INSERT INTO public.notifications (
      title, message, original_message, action_url, target_type, target_user_ids,
      event_type, event_id, sender_id, dedupe_key
    )
    VALUES (
      p_title, p_message, p_message, p_action_url, 'specific', ARRAY[p_recipient_uid::text],
      p_event_type, p_event_id, p_actor_uid, p_dedupe_key
    )
    ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
    RETURNING id INTO v_notif_id;
  END IF;

  IF v_notif_id IS NOT NULL THEN
    INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
    VALUES (p_recipient_uid, v_notif_id, false, p_message)
    ON CONFLICT (notification_id, user_id) DO UPDATE
      SET is_read = false,
          personalized_message = EXCLUDED.personalized_message,
          created_at = now();
  END IF;

  RETURN v_notif_id;
EXCEPTION WHEN OTHERS THEN
  RETURN NULL;
END;
$$;

-- 3. Automatic DB trigger: FOLLOW alerts
CREATE OR REPLACE FUNCTION public.notify_on_new_follow()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_actor_uid uuid;
  v_target_uid uuid;
  v_actor_name text;
BEGIN
  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_actor_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.follower_id OR p.id = NEW.follower_id
  LIMIT 1;

  v_actor_uid := COALESCE(v_actor_uid, NEW.follower_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');

  SELECT p.user_id INTO v_target_uid
  FROM public.profiles p
  WHERE p.user_id = NEW.following_id OR p.id = NEW.following_id
  LIMIT 1;

  v_target_uid := COALESCE(v_target_uid, NEW.following_id);

  PERFORM public.insert_social_alert(
    v_target_uid,
    v_actor_uid,
    'follow',
    v_actor_uid::text,
    'New Follower',
    v_actor_name || ' started following you',
    '/user/' || v_actor_uid::text,
    'follow_trg:' || v_actor_uid::text || ':' || v_target_uid::text || ':' || floor(extract(epoch from now()))::bigint::text
  );

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RETURN NEW;
END;
$$;

-- 4. Automatic DB trigger: LIKE / REACTION alerts
CREATE OR REPLACE FUNCTION public.notify_on_new_reaction()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_actor_uid uuid;
  v_actor_name text;
  v_owner_raw uuid;
  v_owner_uid uuid;
  v_content_id uuid;
  v_content_type text;
  v_is_song boolean := false;
  v_action_url text;
  v_msg text;
BEGIN
  v_content_type := lower(COALESCE(NEW.content_type, 'post'));
  IF v_content_type = 'direct_message' OR v_content_type = 'message' THEN
    RETURN NEW;
  END IF;

  v_content_id := NEW.content_id;
  IF v_content_id IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_actor_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.user_id OR p.id = NEW.user_id
  LIMIT 1;

  v_actor_uid := COALESCE(v_actor_uid, NEW.user_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');

  IF v_content_type = 'comment' AND to_regclass('public.comments') IS NOT NULL THEN
    SELECT c.user_id INTO v_owner_raw FROM public.comments c WHERE c.id = v_content_id LIMIT 1;
    v_msg := v_actor_name || ' liked your comment';
    v_action_url := '/post/' || v_content_id::text || '?comment=' || v_content_id::text || '&actor=' || v_actor_uid::text;
  ELSE
    IF to_regclass('public.user_posts') IS NOT NULL THEN
      SELECT up.user_id INTO v_owner_raw FROM public.user_posts up WHERE up.id = v_content_id LIMIT 1;
    END IF;
    IF v_owner_raw IS NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
      SELECT ps.user_id INTO v_owner_raw FROM public.posted_songs ps WHERE ps.id = v_content_id LIMIT 1;
      IF v_owner_raw IS NOT NULL THEN v_is_song := true; END IF;
    END IF;
    v_msg := v_actor_name || ' liked your ' || CASE WHEN v_is_song OR v_content_type = 'song' THEN 'song' ELSE 'post' END;
    v_action_url := '/post/' || v_content_id::text || '?type=' || CASE WHEN v_is_song OR v_content_type = 'song' THEN 'song' ELSE 'post' END || '&actor=' || v_actor_uid::text;
  END IF;

  IF v_owner_raw IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id INTO v_owner_uid
  FROM public.profiles p
  WHERE p.user_id = v_owner_raw OR p.id = v_owner_raw
  LIMIT 1;
  v_owner_uid := COALESCE(v_owner_uid, v_owner_raw);

  PERFORM public.insert_social_alert(
    v_owner_uid,
    v_actor_uid,
    CASE WHEN v_content_type = 'comment' THEN 'comment_like' ELSE 'like' END,
    v_content_id::text,
    CASE WHEN v_content_type = 'comment' THEN 'Comment Like' ELSE 'New Like' END,
    v_msg,
    v_action_url,
    'like_trg:' || v_actor_uid::text || ':' || v_content_id::text || ':' || floor(extract(epoch from now()))::bigint::text
  );

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RETURN NEW;
END;
$$;

-- 5. Automatic DB trigger: COMMENT & COMMENT REPLY alerts
CREATE OR REPLACE FUNCTION public.notify_on_new_comment()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_actor_uid uuid;
  v_actor_name text;
  v_owner_raw uuid;
  v_owner_uid uuid;
  v_target_id uuid;
  v_is_song boolean := false;
  v_is_story boolean := false;
  v_snippet text;
  v_row_json jsonb;
BEGIN
  v_row_json := to_jsonb(NEW);
  v_target_id := COALESCE(
    NULLIF(v_row_json->>'post_id', '')::uuid,
    NULLIF(v_row_json->>'media_id', '')::uuid,
    NULLIF(v_row_json->>'story_id', '')::uuid
  );
  IF v_target_id IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_actor_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.user_id OR p.id = NEW.user_id
  LIMIT 1;

  v_actor_uid := COALESCE(v_actor_uid, NEW.user_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');
  v_snippet := left(regexp_replace(COALESCE(NEW.content, ''), '^\[photo:\d+\]\s*', ''), 80);

  IF to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT up.user_id INTO v_owner_raw FROM public.user_posts up WHERE up.id = v_target_id LIMIT 1;
  END IF;
  IF v_owner_raw IS NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT ps.user_id INTO v_owner_raw FROM public.posted_songs ps WHERE ps.id = v_target_id LIMIT 1;
    IF v_owner_raw IS NOT NULL THEN v_is_song := true; END IF;
  END IF;
  IF v_owner_raw IS NULL AND to_regclass('public.stories') IS NOT NULL THEN
    SELECT st.user_id INTO v_owner_raw FROM public.stories st WHERE st.id = v_target_id LIMIT 1;
    IF v_owner_raw IS NOT NULL THEN v_is_story := true; END IF;
  END IF;

  IF v_owner_raw IS NOT NULL THEN
    SELECT p.user_id INTO v_owner_uid
    FROM public.profiles p
    WHERE p.user_id = v_owner_raw OR p.id = v_owner_raw
    LIMIT 1;
    v_owner_uid := COALESCE(v_owner_uid, v_owner_raw);

    PERFORM public.insert_social_alert(
      v_owner_uid,
      v_actor_uid,
      'comment',
      v_target_id::text,
      'New Comment',
      v_actor_name || ' commented on your ' || CASE WHEN v_is_story THEN 'story' WHEN v_is_song THEN 'song' ELSE 'post' END
        || CASE WHEN v_snippet <> '' THEN ': "' || v_snippet || '"' ELSE '' END,
      CASE WHEN v_is_story THEN '/story/' || v_target_id::text || '?actor=' || v_actor_uid::text
           ELSE '/post/' || v_target_id::text || '?actor=' || v_actor_uid::text END,
      'comment_trg:' || COALESCE(NEW.id::text, gen_random_uuid()::text)
    );
  END IF;

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RETURN NEW;
END;
$$;

-- 6. Automatic DB trigger: REPOST alerts
CREATE OR REPLACE FUNCTION public.notify_on_new_repost()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_actor_uid uuid;
  v_actor_name text;
  v_owner_raw uuid;
  v_owner_uid uuid;
  v_is_song boolean := false;
BEGIN
  IF NEW.post_id IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_actor_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.user_id OR p.id = NEW.user_id
  LIMIT 1;

  v_actor_uid := COALESCE(v_actor_uid, NEW.user_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');

  IF to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT up.user_id INTO v_owner_raw FROM public.user_posts up WHERE up.id = NEW.post_id LIMIT 1;
  END IF;
  IF v_owner_raw IS NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT ps.user_id INTO v_owner_raw FROM public.posted_songs ps WHERE ps.id = NEW.post_id LIMIT 1;
    IF v_owner_raw IS NOT NULL THEN v_is_song := true; END IF;
  END IF;

  IF v_owner_raw IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id INTO v_owner_uid
  FROM public.profiles p
  WHERE p.user_id = v_owner_raw OR p.id = v_owner_raw
  LIMIT 1;
  v_owner_uid := COALESCE(v_owner_uid, v_owner_raw);

  PERFORM public.insert_social_alert(
    v_owner_uid,
    v_actor_uid,
    'repost',
    NEW.post_id::text,
    'Post Reposted',
    v_actor_name || ' reposted your ' || CASE WHEN v_is_song THEN 'song' ELSE 'post' END,
    '/post/' || NEW.post_id::text || '?type=' || CASE WHEN v_is_song THEN 'song' ELSE 'post' END || '&actor=' || v_actor_uid::text,
    'repost_trg:' || v_actor_uid::text || ':' || NEW.post_id::text || ':' || floor(extract(epoch from now()))::bigint::text
  );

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

  IF to_regclass('public.reactions') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_on_new_reaction ON public.reactions;
    CREATE TRIGGER trg_notify_on_new_reaction
      AFTER INSERT ON public.reactions
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_on_new_reaction();
  END IF;

  IF to_regclass('public.comments') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_on_new_comment ON public.comments;
    CREATE TRIGGER trg_notify_on_new_comment
      AFTER INSERT ON public.comments
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_on_new_comment();
  END IF;

  IF to_regclass('public.reposts') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_on_new_repost ON public.reposts;
    CREATE TRIGGER trg_notify_on_new_repost
      AFTER INSERT ON public.reposts
      FOR EACH ROW
      EXECUTE FUNCTION public.notify_on_new_repost();
  END IF;
END
$$;

-- 7. Clean up phantom unread self-messages & upgrade mark_dm_thread_read
DO $$
BEGIN
  IF to_regclass('public.direct_messages') IS NOT NULL THEN
    -- Mark any accidental self-sent messages as read so they never cause a phantom unread badge
    UPDATE public.direct_messages
    SET is_read = true
    WHERE is_read = false
      AND sender_id::text = receiver_id::text;

    -- Also mark any soft-deleted messages as read if is_deleted column exists
    IF EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = 'public' AND table_name = 'direct_messages' AND column_name = 'is_deleted'
    ) THEN
      EXECUTE 'UPDATE public.direct_messages SET is_read = true WHERE is_read = false AND is_deleted = true';
    END IF;
  END IF;
END
$$;

-- 8. Ensure notifications & user_notifications RLS allows reading/updating/deleting rows targeted to auth.uid() OR profiles.id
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

  IF to_regclass('public.notifications') IS NOT NULL THEN
    ALTER TABLE public.notifications ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "notifications_select_recipient_unified" ON public.notifications;
    CREATE POLICY "notifications_select_recipient_unified"
      ON public.notifications FOR SELECT
      TO authenticated
      USING (
        EXISTS (
          SELECT 1 FROM public.user_notifications un
          WHERE un.notification_id = notifications.id
            AND (
              un.user_id = auth.uid()
              OR un.user_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
            )
        )
      );
  END IF;
END
$$;

-- 9. Ensure Realtime publication includes notifications, user_notifications, direct_messages, and social tables
DO $$
DECLARE
  v_tbl text;
BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    FOREACH v_tbl IN ARRAY ARRAY['user_notifications', 'notifications', 'direct_messages', 'follows', 'reactions', 'comments', 'reposts'] LOOP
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

-- 10. Reload PostgREST schema cache
NOTIFY pgrst, 'reload schema';
