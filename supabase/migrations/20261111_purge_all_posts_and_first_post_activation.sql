-- =========================================================================
-- BANTERLORE INVITE ACTIVATION & FRESH LAUNCH PURGE
-- 1. Invite Activation: Invitee must publish at least 1 post to become 'valid'
-- 2. Fresh Slate: Purge all existing demo/test posts, comments, reactions & storage
-- =========================================================================

-- Step 1: Ensure columns exist on invites
ALTER TABLE IF EXISTS public.invites
  ADD COLUMN IF NOT EXISTS activated_at TIMESTAMPTZ DEFAULT NULL;

-- Step 2: Update status check constraint on invites to support 'pending_post'
DO $$
BEGIN
  -- Drop existing status check if present
  ALTER TABLE public.invites DROP CONSTRAINT IF EXISTS invites_status_check;
  -- Re-add check with pending_post
  ALTER TABLE public.invites ADD CONSTRAINT invites_status_check 
    CHECK (status IN ('pending_post', 'valid', 'flagged', 'claimed'));
EXCEPTION
  WHEN OTHERS THEN
    NULL;
END $$;

-- Ensure device token uniqueness applies only to successfully validated invites
DROP INDEX IF EXISTS public.idx_invites_unique_valid_device;
CREATE UNIQUE INDEX idx_invites_unique_valid_device 
  ON public.invites(device_token) 
  WHERE status = 'valid';

CREATE INDEX IF NOT EXISTS idx_invites_status ON public.invites(status);

-- =========================================================================
-- Step 3: Trigger Function: Automatically activate invite on first post
-- Whenever a user inserts a post into public.user_posts or public.posted_songs,
-- check if they have a pending invite, and if so, promote it to 'valid'.
-- =========================================================================
CREATE OR REPLACE FUNCTION public.check_invite_first_post_activation()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_invite_id UUID;
  v_inviter UUID;
  v_device TEXT;
BEGIN
  -- Find pending invite for this author
  SELECT id, inviter_id, device_token 
  INTO v_invite_id, v_inviter, v_device
  FROM public.invites
  WHERE invitee_id = NEW.user_id 
    AND status = 'pending_post'
  LIMIT 1;

  IF v_invite_id IS NOT NULL THEN
    -- Check if device has not already been used by another valid invite
    IF NOT EXISTS (
      SELECT 1 FROM public.invites 
      WHERE device_token = v_device 
        AND status = 'valid' 
        AND id <> v_invite_id
    ) THEN
      UPDATE public.invites
      SET status = 'valid',
          activated_at = NOW()
      WHERE id = v_invite_id;
    ELSE
      -- Duplicate physical device attempt
      UPDATE public.invites
      SET status = 'flagged',
          flag_reason = 'Physical device already used for prior valid invite'
      WHERE id = v_invite_id;
    END IF;
  END IF;

  RETURN NEW;
END;
$$;

-- Attach trigger to user_posts
DROP TRIGGER IF EXISTS trg_invite_first_post_activation ON public.user_posts;
CREATE TRIGGER trg_invite_first_post_activation
  AFTER INSERT ON public.user_posts
  FOR EACH ROW
  EXECUTE FUNCTION public.check_invite_first_post_activation();

-- Attach trigger to posted_songs if it exists
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'posted_songs') THEN
    DROP TRIGGER IF EXISTS trg_invite_first_song_activation ON public.posted_songs;
    CREATE TRIGGER trg_invite_first_song_activation
      AFTER INSERT ON public.posted_songs
      FOR EACH ROW
      EXECUTE FUNCTION public.check_invite_first_post_activation();
  END IF;
END $$;

-- =========================================================================
-- Step 4: Update RPC record_invite to enforce first-post activation
-- =========================================================================
CREATE OR REPLACE FUNCTION public.record_invite(
  p_inviter_id UUID,
  p_invitee_id UUID,
  p_device_token TEXT,
  p_ip_address TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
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
  -- Validate inputs
  IF p_inviter_id IS NULL OR p_invitee_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'Invalid user parameters');
  END IF;

  IF p_device_token IS NULL OR trim(p_device_token) = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Device token is required');
  END IF;

  -- Rule 1: No self-invites
  IF p_inviter_id = p_invitee_id THEN
    RETURN jsonb_build_object('success', false, 'error', 'Self-invitation is prohibited');
  END IF;

  -- Rule 2: Check if inviter shares the same device token
  SELECT device_token INTO v_inviter_device FROM public.profiles WHERE user_id = p_inviter_id;
  IF v_inviter_device IS NOT NULL AND v_inviter_device = p_device_token THEN
    INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status, flag_reason)
    VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'flagged', 'Same device as inviter');

    RETURN jsonb_build_object('success', false, 'error', 'Fraud detected: Inviter and invitee share the same physical device');
  END IF;

  -- Rule 3: Ensure device has never been used for any prior valid invite
  SELECT id INTO v_existing_invite FROM public.invites 
  WHERE device_token = p_device_token AND status = 'valid';

  IF v_existing_invite IS NOT NULL THEN
    INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status, flag_reason)
    VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'flagged', 'Device already invited previously');

    RETURN jsonb_build_object('success', false, 'error', 'This device has already been invited');
  END IF;

  -- Rule 4: Check if invitee already published at least 1 post
  SELECT COUNT(*) INTO v_existing_post_count
  FROM public.user_posts
  WHERE user_id = p_invitee_id;

  IF v_existing_post_count > 0 THEN
    v_status := 'valid';
  ELSE
    v_status := 'pending_post';
  END IF;

  -- Save invite record
  INSERT INTO public.invites (
    inviter_id, 
    invitee_id, 
    device_token, 
    ip_address, 
    status,
    activated_at
  ) VALUES (
    p_inviter_id, 
    p_invitee_id, 
    p_device_token, 
    p_ip_address, 
    v_status,
    CASE WHEN v_status = 'valid' THEN NOW() ELSE NULL END
  );

  -- Store device token on invitee profile if missing
  UPDATE public.profiles 
  SET device_token = p_device_token 
  WHERE user_id = p_invitee_id AND (device_token IS NULL OR device_token = '');

  -- Count valid and pending invites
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

-- =========================================================================
-- Step 5: Update get_invite_status to return valid and pending counts
-- =========================================================================
CREATE OR REPLACE FUNCTION public.get_invite_status(p_user_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_valid_count INT;
  v_pending_count INT;
  v_is_verified BOOLEAN;
  v_name_last_changed TIMESTAMPTZ;
  v_can_claim BOOLEAN;
  v_cooldown_remaining_days INT := 0;
BEGIN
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

-- =========================================================================
-- Step 6: PURGE ALL POSTS, SONGS, COMMENTS & STORAGE OBJECTS FOR FRESH LAUNCH
-- Wipes all test/demo posts and associated media cleanly
-- =========================================================================
CREATE OR REPLACE FUNCTION public.purge_all_posts()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_deleted_posts INT := 0;
  v_deleted_songs INT := 0;
BEGIN
  -- 1. Delete comments & interactions
  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'post_comments') THEN
    DELETE FROM public.post_comments;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'comments') THEN
    DELETE FROM public.comments;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'reactions') THEN
    DELETE FROM public.reactions;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'post_likes') THEN
    DELETE FROM public.post_likes;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'post_views') THEN
    DELETE FROM public.post_views;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'post_shares') THEN
    DELETE FROM public.post_shares;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'post_bookmarks') THEN
    DELETE FROM public.post_bookmarks;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'post_reports') THEN
    DELETE FROM public.post_reports;
  END IF;

  -- 2. Delete all posted songs
  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'posted_songs') THEN
    GET DIAGNOSTICS v_deleted_songs = ROW_COUNT;
    DELETE FROM public.posted_songs;
  END IF;

  -- 3. Delete all user posts
  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'user_posts') THEN
    DELETE FROM public.user_posts;
    GET DIAGNOSTICS v_deleted_posts = ROW_COUNT;
  END IF;

  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'posts') THEN
    DELETE FROM public.posts;
  END IF;

  -- 4. Purge storage objects in post buckets if storage schema exists
  BEGIN
    DELETE FROM storage.objects 
    WHERE bucket_id IN ('post-media', 'posts', 'user-posts', 'user_posts', 'song-covers', 'song-audio');
  EXCEPTION
    WHEN OTHERS THEN
      NULL; -- ignore if storage schema permissions restrict
  END;

  -- 5. Reset posts counters on profiles
  BEGIN
    UPDATE public.profiles SET posts_count = 0 WHERE posts_count > 0;
  EXCEPTION
    WHEN OTHERS THEN
      NULL;
  END;

  RETURN jsonb_build_object(
    'success', true,
    'purged_posts_count', v_deleted_posts,
    'purged_songs_count', v_deleted_songs,
    'message', 'All posts and media purged. Clean slate for Play Store launch.'
  );
END;
$$;

-- Grant execution to public / anon
GRANT EXECUTE ON FUNCTION public.record_invite TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.get_invite_status TO anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.purge_all_posts TO anon, authenticated, service_role;

-- Execute initial purge
SELECT public.purge_all_posts();
