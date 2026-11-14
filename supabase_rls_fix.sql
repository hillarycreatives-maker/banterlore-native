-- ============================================================================
-- BanterLore Supabase Postgres & Storage RLS Fix Script
-- ============================================================================
-- PURPOSE:
--   This script fixes PostgreSQL Row-Level Security (code 42501) errors for:
--     1. Direct Messages & Banter Shares (public.direct_messages)
--     2. Comments & Replies (public.comments)
--     3. Likes / Reactions (public.reactions)
--     4. Reposts (public.reposts)
--     5. DM Notification inserts (public.notifications, public.user_notifications)
--     6. Chat Media Bucket (storage.buckets / storage.objects for 'chat-attachments')
--
--   NOTE: Feed post/video file uploads go through the Cloudflare R2 Edge Function
--   ('r2-storage') and already work. This script fixes the Supabase Postgres
--   database rows saved *when* sending DMs, chat photos/videos, Banter shares,
--   comments, likes, and reposts.
--
-- HOW TO RUN:
--   Supabase Dashboard -> SQL Editor -> New Query -> Paste & Run.
--   Safe and idempotent to run multiple times.
-- ============================================================================

-- 1. Helper: Matches EITHER auth.uid() directly OR the user's profiles.id
CREATE OR REPLACE FUNCTION public.is_banterlore_owner(target_id text)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT auth.uid() IS NOT NULL AND (
    target_id = auth.uid()::text
    OR EXISTS (
      SELECT 1
      FROM public.profiles p
      WHERE p.id::text = target_id
        AND p.user_id::text = auth.uid()::text
    )
  );
$$;

REVOKE ALL ON FUNCTION public.is_banterlore_owner(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.is_banterlore_owner(text) TO authenticated, anon;

-- 2. DIRECT MESSAGES (text DMs, Share Banter DMs, chat photos/videos/stickers)
DO $$
BEGIN
  IF to_regclass('public.direct_messages') IS NOT NULL THEN
    ALTER TABLE public.direct_messages ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "dm_select_own" ON public.direct_messages;
    DROP POLICY IF EXISTS "dm_insert_own" ON public.direct_messages;
    DROP POLICY IF EXISTS "dm_update_own" ON public.direct_messages;
    DROP POLICY IF EXISTS "dm_delete_own" ON public.direct_messages;
    DROP POLICY IF EXISTS "Users can view their own messages" ON public.direct_messages;
    DROP POLICY IF EXISTS "Users can send messages" ON public.direct_messages;
    DROP POLICY IF EXISTS "Users can update their own messages" ON public.direct_messages;
    DROP POLICY IF EXISTS "Users can delete their own messages" ON public.direct_messages;

    CREATE POLICY "dm_select_own"
      ON public.direct_messages
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(sender_id::text)
        OR public.is_banterlore_owner(receiver_id::text)
      );

    CREATE POLICY "dm_insert_own"
      ON public.direct_messages
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(sender_id::text)
      );

    CREATE POLICY "dm_update_own"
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

    CREATE POLICY "dm_delete_own"
      ON public.direct_messages
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(sender_id::text)
        OR public.is_banterlore_owner(receiver_id::text)
      );
  END IF;
END $$;

-- 3. COMMENTS
DO $$
BEGIN
  IF to_regclass('public.comments') IS NOT NULL THEN
    ALTER TABLE public.comments ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "comments_select_all" ON public.comments;
    DROP POLICY IF EXISTS "comments_insert_own" ON public.comments;
    DROP POLICY IF EXISTS "comments_update_own" ON public.comments;
    DROP POLICY IF EXISTS "comments_delete_own" ON public.comments;

    CREATE POLICY "comments_select_all"
      ON public.comments
      FOR SELECT
      TO anon, authenticated
      USING (true);

    CREATE POLICY "comments_insert_own"
      ON public.comments
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "comments_update_own"
      ON public.comments
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "comments_delete_own"
      ON public.comments
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      );
  END IF;
END $$;

-- 4. REACTIONS (Likes on posts/stories/comments/DMs)
DO $$
BEGIN
  IF to_regclass('public.reactions') IS NOT NULL THEN
    ALTER TABLE public.reactions ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "reactions_select_all" ON public.reactions;
    DROP POLICY IF EXISTS "reactions_insert_own" ON public.reactions;
    DROP POLICY IF EXISTS "reactions_update_own" ON public.reactions;
    DROP POLICY IF EXISTS "reactions_delete_own" ON public.reactions;

    CREATE POLICY "reactions_select_all"
      ON public.reactions
      FOR SELECT
      TO anon, authenticated
      USING (true);

    CREATE POLICY "reactions_insert_own"
      ON public.reactions
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "reactions_update_own"
      ON public.reactions
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "reactions_delete_own"
      ON public.reactions
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      );
  END IF;
END $$;

-- 5. REPOSTS
DO $$
BEGIN
  IF to_regclass('public.reposts') IS NOT NULL THEN
    ALTER TABLE public.reposts ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "reposts_select_all" ON public.reposts;
    DROP POLICY IF EXISTS "reposts_insert_own" ON public.reposts;
    DROP POLICY IF EXISTS "reposts_delete_own" ON public.reposts;

    CREATE POLICY "reposts_select_all"
      ON public.reposts
      FOR SELECT
      TO anon, authenticated
      USING (true);

    CREATE POLICY "reposts_insert_own"
      ON public.reposts
      FOR INSERT
      TO authenticated
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "reposts_delete_own"
      ON public.reposts
      FOR DELETE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      );
  END IF;
END $$;

-- 6. NOTIFICATIONS & USER_NOTIFICATIONS (used when notifying DM/share recipients)
DO $$
BEGIN
  IF to_regclass('public.notifications') IS NOT NULL THEN
    ALTER TABLE public.notifications ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "notifications_select_auth" ON public.notifications;
    DROP POLICY IF EXISTS "notifications_insert_auth" ON public.notifications;

    CREATE POLICY "notifications_select_auth"
      ON public.notifications
      FOR SELECT
      TO authenticated
      USING (true);

    CREATE POLICY "notifications_insert_auth"
      ON public.notifications
      FOR INSERT
      TO authenticated
      WITH CHECK (auth.uid() IS NOT NULL);
  END IF;

  IF to_regclass('public.user_notifications') IS NOT NULL THEN
    ALTER TABLE public.user_notifications ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "user_notifications_select_own" ON public.user_notifications;
    DROP POLICY IF EXISTS "user_notifications_insert_auth" ON public.user_notifications;
    DROP POLICY IF EXISTS "user_notifications_update_own" ON public.user_notifications;

    CREATE POLICY "user_notifications_select_own"
      ON public.user_notifications
      FOR SELECT
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      );

    CREATE POLICY "user_notifications_insert_auth"
      ON public.user_notifications
      FOR INSERT
      TO authenticated
      WITH CHECK (auth.uid() IS NOT NULL);

    CREATE POLICY "user_notifications_update_own"
      ON public.user_notifications
      FOR UPDATE
      TO authenticated
      USING (
        public.is_banterlore_owner(user_id::text)
      )
      WITH CHECK (
        public.is_banterlore_owner(user_id::text)
      );
  END IF;
END $$;

-- 7. SUPABASE STORAGE BUCKET FOR CHAT ATTACHMENTS (photos, videos, voice notes)
INSERT INTO storage.buckets (id, name, public)
VALUES ('chat-attachments', 'chat-attachments', true)
ON CONFLICT (id) DO UPDATE SET public = true;

DROP POLICY IF EXISTS "chat_attachments_public_read" ON storage.objects;
DROP POLICY IF EXISTS "chat_attachments_auth_insert" ON storage.objects;
DROP POLICY IF EXISTS "chat_attachments_auth_update" ON storage.objects;
DROP POLICY IF EXISTS "chat_attachments_auth_delete" ON storage.objects;

CREATE POLICY "chat_attachments_public_read"
  ON storage.objects
  FOR SELECT
  TO anon, authenticated
  USING (bucket_id = 'chat-attachments');

CREATE POLICY "chat_attachments_auth_insert"
  ON storage.objects
  FOR INSERT
  TO authenticated
  WITH CHECK (bucket_id = 'chat-attachments' AND auth.uid() IS NOT NULL);

CREATE POLICY "chat_attachments_auth_update"
  ON storage.objects
  FOR UPDATE
  TO authenticated
  USING (bucket_id = 'chat-attachments' AND auth.uid() = owner);

CREATE POLICY "chat_attachments_auth_delete"
  ON storage.objects
  FOR DELETE
  TO authenticated
  USING (bucket_id = 'chat-attachments' AND auth.uid() = owner);
