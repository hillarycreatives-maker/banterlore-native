-- Music distribution hardening: schema compatibility, moderation enforcement,
-- admin auditability, and safe coin-unlock accounting.
BEGIN;

-- The native music-video uploader writes the video rendition alongside the song.
ALTER TABLE public.posted_songs
  ADD COLUMN IF NOT EXISTS video_url text;

-- New releases must never become public merely because a client inserted a row.
ALTER TABLE public.posted_songs
  ALTER COLUMN is_active SET DEFAULT false;
ALTER TABLE public.posted_songs
  ALTER COLUMN moderation_status SET DEFAULT 'pending';

-- Admin actions in the existing Music Artist Hub update is_active directly.
-- This policy allows only platform admins to perform that privileged update/delete.
DROP POLICY IF EXISTS posted_songs_admin_update ON public.posted_songs;
CREATE POLICY posted_songs_admin_update
  ON public.posted_songs
  FOR UPDATE
  TO authenticated
  USING (public.is_platform_admin())
  WITH CHECK (public.is_platform_admin());

DROP POLICY IF EXISTS posted_songs_admin_delete ON public.posted_songs;
CREATE POLICY posted_songs_admin_delete
  ON public.posted_songs
  FOR DELETE
  TO authenticated
  USING (public.is_platform_admin());

-- Authenticated artists may create and edit their own metadata, but cannot
-- approve, publish, or replace the privileged full-master pointer themselves.
CREATE OR REPLACE FUNCTION public.enforce_posted_song_moderation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
BEGIN
  IF auth.uid() IS NULL OR public.is_platform_admin() THEN
    IF TG_OP = 'UPDATE'
       AND auth.uid() IS NOT NULL
       AND public.is_platform_admin()
       AND NEW.is_active IS DISTINCT FROM OLD.is_active THEN
      NEW.moderation_status := CASE WHEN NEW.is_active THEN 'approved' ELSE 'held' END;
    END IF;
    RETURN NEW;
  END IF;

  IF TG_OP = 'INSERT' THEN
    NEW.is_active := false;
    NEW.moderation_status := 'pending';
    NEW.full_audio_url := NULL;
    RETURN NEW;
  END IF;

  IF NEW.is_active IS DISTINCT FROM OLD.is_active
     OR NEW.moderation_status IS DISTINCT FROM OLD.moderation_status
     OR NEW.full_audio_url IS DISTINCT FROM OLD.full_audio_url THEN
    RAISE EXCEPTION 'Only Banterlore moderators can change music publication or master-audio status'
      USING ERRCODE = '42501';
  END IF;

  RETURN NEW;
END;
$function$;

REVOKE ALL ON FUNCTION public.enforce_posted_song_moderation() FROM PUBLIC, anon, authenticated;

DROP TRIGGER IF EXISTS posted_songs_moderation_guard ON public.posted_songs;
CREATE TRIGGER posted_songs_moderation_guard
  BEFORE INSERT OR UPDATE ON public.posted_songs
  FOR EACH ROW
  EXECUTE FUNCTION public.enforce_posted_song_moderation();

-- Durable audit history for the Music Artist Hub and future music reporting.
CREATE TABLE IF NOT EXISTS public.music_distribution_audit (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  song_id uuid,
  artist_profile_id uuid,
  actor_user_id uuid,
  action text NOT NULL,
  old_moderation_status text,
  new_moderation_status text,
  old_is_active boolean,
  new_is_active boolean,
  metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.music_distribution_audit ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.music_distribution_audit FROM PUBLIC, anon, authenticated;
GRANT SELECT ON public.music_distribution_audit TO authenticated;

DROP POLICY IF EXISTS music_distribution_audit_admin_read ON public.music_distribution_audit;
CREATE POLICY music_distribution_audit_admin_read
  ON public.music_distribution_audit
  FOR SELECT
  TO authenticated
  USING (public.is_platform_admin());

CREATE OR REPLACE FUNCTION public.audit_music_distribution_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
DECLARE
  v_action text;
  v_song_id uuid;
  v_artist_profile_id uuid;
  v_old_status text;
  v_new_status text;
  v_old_active boolean;
  v_new_active boolean;
  v_metadata jsonb;
BEGIN
  IF TG_OP = 'DELETE' THEN
    v_action := 'deleted';
    v_song_id := OLD.id;
    v_artist_profile_id := OLD.user_id;
    v_old_status := OLD.moderation_status;
    v_old_active := OLD.is_active;
    v_metadata := jsonb_build_object('title', OLD.title, 'artist_name', OLD.artist_name);
  ELSIF TG_OP = 'INSERT' THEN
    v_action := 'submitted';
    v_song_id := NEW.id;
    v_artist_profile_id := NEW.user_id;
    v_new_status := NEW.moderation_status;
    v_new_active := NEW.is_active;
    v_metadata := jsonb_build_object('title', NEW.title, 'artist_name', NEW.artist_name, 'has_audio', NULLIF(NEW.audio_url, '') IS NOT NULL, 'has_video', NULLIF(NEW.video_url, '') IS NOT NULL);
  ELSE
    IF NEW.is_active IS NOT DISTINCT FROM OLD.is_active
       AND NEW.moderation_status IS NOT DISTINCT FROM OLD.moderation_status THEN
      RETURN NEW;
    END IF;
    v_action := CASE
      WHEN NEW.is_active = true AND OLD.is_active IS DISTINCT FROM true THEN 'approved'
      WHEN NEW.is_active = false AND OLD.is_active IS DISTINCT FROM false THEN 'held'
      ELSE 'moderation_changed'
    END;
    v_song_id := NEW.id;
    v_artist_profile_id := NEW.user_id;
    v_old_status := OLD.moderation_status;
    v_new_status := NEW.moderation_status;
    v_old_active := OLD.is_active;
    v_new_active := NEW.is_active;
    v_metadata := jsonb_build_object('title', NEW.title, 'artist_name', NEW.artist_name);
  END IF;

  INSERT INTO public.music_distribution_audit (
    song_id, artist_profile_id, actor_user_id, action,
    old_moderation_status, new_moderation_status,
    old_is_active, new_is_active, metadata
  ) VALUES (
    v_song_id, v_artist_profile_id, auth.uid(), v_action,
    v_old_status, v_new_status, v_old_active, v_new_active, COALESCE(v_metadata, '{}'::jsonb)
  );

  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END;
$function$;

REVOKE ALL ON FUNCTION public.audit_music_distribution_change() FROM PUBLIC, anon, authenticated;

DROP TRIGGER IF EXISTS posted_songs_distribution_audit ON public.posted_songs;
CREATE TRIGGER posted_songs_distribution_audit
  AFTER INSERT OR UPDATE OR DELETE ON public.posted_songs
  FOR EACH ROW
  EXECUTE FUNCTION public.audit_music_distribution_change();

-- This trigger function is internal-only; it must not be exposed as an RPC.
REVOKE ALL ON FUNCTION public.notify_followers_on_new_song() FROM PUBLIC, anon, authenticated;

-- Coin unlocks must target approved, active releases and use the right profile IDs:
-- wallets are keyed by auth.users.id, while coin_transactions.user_id references profiles.id.
CREATE OR REPLACE FUNCTION public.unlock_music_with_coins(
  p_media_id uuid,
  p_media_type text DEFAULT 'audio',
  p_cost_coins numeric DEFAULT 1,
  p_artist_share_coins numeric DEFAULT 0.7,
  p_app_fee_coins numeric DEFAULT 0.3
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
DECLARE
  v_user_id uuid := auth.uid();
  v_viewer_profile_id uuid;
  v_owner_profile_id uuid;
  v_owner_auth_user_id uuid;
  v_is_video boolean;
  v_cost numeric;
  v_artist_share numeric;
  v_app_fee numeric;
  v_full_url text;
  v_title text;
  v_balance numeric := 0;
BEGIN
  IF v_user_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'unauthenticated');
  END IF;

  IF lower(COALESCE(p_media_type, 'audio')) NOT IN ('audio', 'video') THEN
    RETURN jsonb_build_object('success', false, 'error', 'invalid_media_type');
  END IF;

  SELECT id INTO v_viewer_profile_id
  FROM public.profiles
  WHERE user_id = v_user_id
  LIMIT 1;

  IF v_viewer_profile_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'profile_not_found');
  END IF;

  v_is_video := lower(COALESCE(p_media_type, 'audio')) = 'video';
  v_cost := CASE WHEN v_is_video THEN 4 ELSE 1 END;
  v_artist_share := CASE WHEN v_is_video THEN 3 ELSE 0.7 END;
  v_app_fee := CASE WHEN v_is_video THEN 1 ELSE 0.3 END;

  IF v_is_video THEN
    SELECT ps.user_id, NULLIF(ps.video_url, ''), COALESCE(ps.title, 'Music Video')
      INTO v_owner_profile_id, v_full_url, v_title
    FROM public.posted_songs ps
    WHERE ps.id = p_media_id
      AND COALESCE(ps.is_active, false) = true
      AND COALESCE(ps.moderation_status, 'pending') = 'approved'
      AND NULLIF(ps.video_url, '') IS NOT NULL
    LIMIT 1;

    IF NOT FOUND THEN
      SELECT up.user_id, NULLIF(up.media_url, ''), LEFT(COALESCE(up.caption, 'Music Video'), 60)
        INTO v_owner_profile_id, v_full_url, v_title
      FROM public.user_posts up
      WHERE up.id = p_media_id
        AND lower(COALESCE(up.post_type, '')) = 'video'
        AND COALESCE(up.is_published, false) = true
        AND COALESCE(up.moderation_status, 'pending') = 'approved'
        AND NULLIF(up.media_url, '') IS NOT NULL
      LIMIT 1;
    END IF;
  ELSE
    SELECT ps.user_id, COALESCE(NULLIF(ps.full_audio_url, ''), NULLIF(ps.audio_url, '')), COALESCE(ps.title, 'Song')
      INTO v_owner_profile_id, v_full_url, v_title
    FROM public.posted_songs ps
    WHERE ps.id = p_media_id
      AND COALESCE(ps.is_active, false) = true
      AND COALESCE(ps.moderation_status, 'pending') = 'approved'
      AND NULLIF(ps.audio_url, '') IS NOT NULL
    LIMIT 1;
  END IF;

  IF v_full_url IS NULL OR v_owner_profile_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'media_not_found');
  END IF;

  SELECT p.user_id INTO v_owner_auth_user_id
  FROM public.profiles p
  WHERE p.id = v_owner_profile_id
  LIMIT 1;

  -- Artists can access their own approved release without paying.
  IF v_owner_profile_id = v_viewer_profile_id THEN
    RETURN jsonb_build_object('success', true, 'owner_access', true, 'full_audio_url', v_full_url);
  END IF;

  -- Serialize purchases per viewer, then re-check the unlock ledger to prevent
  -- duplicate charges when two requests race for the same release.
  SELECT balance INTO v_balance
  FROM public.wallets
  WHERE user_id = v_user_id
  FOR UPDATE;

  IF v_is_video THEN
    IF EXISTS (SELECT 1 FROM public.music_video_unlocks WHERE user_id = v_user_id AND post_id = p_media_id) THEN
      RETURN jsonb_build_object('success', true, 'already_unlocked', true, 'full_audio_url', v_full_url);
    END IF;
  ELSE
    IF EXISTS (SELECT 1 FROM public.song_unlocks WHERE user_id = v_user_id AND song_id = p_media_id) THEN
      RETURN jsonb_build_object('success', true, 'already_unlocked', true, 'full_audio_url', v_full_url);
    END IF;
  END IF;

  IF COALESCE(v_balance, 0) < v_cost THEN
    RETURN jsonb_build_object('success', false, 'error', 'insufficient_coins', 'required', v_cost, 'balance', COALESCE(v_balance, 0));
  END IF;

  UPDATE public.wallets
  SET balance = balance - v_cost
  WHERE user_id = v_user_id;

  INSERT INTO public.coin_transactions (user_id, amount, transaction_type, description, status)
  VALUES (
    v_viewer_profile_id,
    -v_cost,
    CASE WHEN v_is_video THEN 'music_video_unlock' ELSE 'song_unlock' END,
    CASE WHEN v_is_video THEN 'Unlocked full music video: ' || v_title ELSE 'Unlocked full song: ' || v_title END,
    'completed'
  );

  IF v_owner_auth_user_id IS NOT NULL THEN
    UPDATE public.wallets
    SET balance = COALESCE(balance, 0) + v_artist_share
    WHERE user_id = v_owner_auth_user_id;

    IF NOT FOUND THEN
      INSERT INTO public.wallets (user_id, balance)
      VALUES (v_owner_auth_user_id, v_artist_share);
    END IF;

    INSERT INTO public.coin_transactions (user_id, amount, transaction_type, description, status)
    VALUES (
      v_owner_profile_id,
      v_artist_share,
      'song_unlock_earning',
      CASE WHEN v_is_video THEN 'Music video unlock earning: ' || v_title ELSE 'Song unlock earning: ' || v_title END,
      'completed'
    );
  END IF;

  IF v_is_video THEN
    INSERT INTO public.music_video_unlocks (user_id, post_id, coins_paid, artist_share_coins, app_fee_coins)
    VALUES (v_user_id, p_media_id, v_cost, v_artist_share, v_app_fee)
    ON CONFLICT (user_id, post_id) DO NOTHING;
  ELSE
    INSERT INTO public.song_unlocks (user_id, song_id)
    VALUES (v_user_id, p_media_id)
    ON CONFLICT DO NOTHING;
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'media_type', CASE WHEN v_is_video THEN 'video' ELSE 'audio' END,
    'cost_coins', v_cost,
    'artist_share_coins', v_artist_share,
    'app_fee_coins', v_app_fee,
    'full_audio_url', v_full_url
  );
END;
$function$;

REVOKE ALL ON FUNCTION public.unlock_music_with_coins(uuid, text, numeric, numeric, numeric) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.unlock_music_with_coins(uuid, text, numeric, numeric, numeric) TO authenticated, service_role;

COMMIT;
