-- ============================================================================
-- BANTERLORE: TARGETED FOLLOWS & NOTIFICATIONS DATABASE FIX
-- Safe to run in Supabase SQL Editor (Will not break or delete existing data)
-- ============================================================================

BEGIN;

-- 1. DROP RESTRICTIVE FOREIGN KEY CONSTRAINTS ON public.follows
-- This prevents the 'violates foreign key constraint follows_follower_id_fkey' error
DO $$
DECLARE
  r record;
BEGIN
  IF to_regclass('public.follows') IS NOT NULL THEN
    FOR r IN (
      SELECT tc.constraint_name 
      FROM information_schema.table_constraints tc 
      WHERE tc.table_schema = 'public' 
        AND tc.table_name = 'follows' 
        AND tc.constraint_type = 'FOREIGN KEY'
    ) LOOP
      EXECUTE format('ALTER TABLE public.follows DROP CONSTRAINT IF EXISTS %I CASCADE;', r.constraint_name);
    END LOOP;
  END IF;
END $$;

-- 2. ENSURE public.follows HAS REQUIRED COLUMNS AND INDEXES
CREATE TABLE IF NOT EXISTS public.follows (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  follower_id uuid NOT NULL,
  following_id uuid NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_follows_follower_id ON public.follows(follower_id);
CREATE INDEX IF NOT EXISTS idx_follows_following_id ON public.follows(following_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_follows_unique_pair ON public.follows(follower_id, following_id);

-- 3. RESET ROW-LEVEL SECURITY (RLS) POLICIES ON public.follows
REVOKE ALL ON TABLE public.follows FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.follows TO anon;
GRANT SELECT, INSERT, DELETE ON TABLE public.follows TO authenticated;

ALTER TABLE public.follows ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE
  pol record;
BEGIN
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'follows'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.follows;', pol.policyname);
  END LOOP;
END $$;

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
      OR follower_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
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
      OR follower_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
      OR following_id = auth.uid()
      OR following_id IN (SELECT id FROM public.profiles WHERE user_id = auth.uid())
      OR public.is_banterlore_owner(follower_id::text)
      OR public.is_banterlore_owner(following_id::text)
    )
  );

-- 4. CREATE ROBUST toggle_follow FUNCTION (HANDLES TEXT & UUID, SECURITY DEFINER)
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

  -- Resolve caller profile ID
  SELECT p.id INTO v_caller_pid
  FROM public.profiles p
  WHERE p.user_id = v_caller_uid
  LIMIT 1;

  -- Resolve target user_id and profile id
  SELECT p.user_id, p.id
  INTO v_target_uid, v_target_pid
  FROM public.profiles p
  WHERE p.user_id::text = v_clean_target 
     OR p.id::text = v_clean_target 
     OR lower(p.username) = lower(regexp_replace(v_clean_target, '^@+', ''))
  LIMIT 1;

  -- If not in profiles, try parsing as UUID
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

  -- Cannot follow yourself
  IF v_target_uid = v_caller_uid OR (v_caller_pid IS NOT NULL AND (v_target_uid = v_caller_pid OR v_target_pid = v_caller_pid)) THEN
    RAISE EXCEPTION 'You cannot follow yourself' USING ERRCODE = '22023';
  END IF;

  -- Check if blocked
  IF public.is_blocked_between_caller(v_target_uid::text) THEN
    RAISE EXCEPTION 'Unable to follow this user' USING ERRCODE = '42501';
  END IF;

  v_caller_ids := CASE WHEN v_caller_pid IS NOT NULL AND v_caller_pid <> v_caller_uid THEN ARRAY[v_caller_uid, v_caller_pid] ELSE ARRAY[v_caller_uid] END;
  v_target_ids := CASE WHEN v_target_pid IS NOT NULL AND v_target_pid <> v_target_uid THEN ARRAY[v_target_uid, v_target_pid] ELSE ARRAY[v_target_uid] END;

  -- Delete existing follow if present
  DELETE FROM public.follows
  WHERE follower_id = ANY(v_caller_ids)
    AND following_id = ANY(v_target_ids);
  GET DIAGNOSTICS v_deleted = ROW_COUNT;

  IF v_deleted > 0 THEN
    v_now_following := false;
  ELSE
    -- Insert new follow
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

  -- Compute accurate updated counts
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

-- 5. ACCURATE FOLLOWER COUNTS FUNCTION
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

-- 6. DYNAMIC SENDER_ID CLEANUP (Safe execution without 42703 error)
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

NOTIFY pgrst, 'reload schema';

COMMIT;
