-- Keep full music masters private; only signed, short-lived URLs may leave the server.
-- Public audio_url/preview_url remain the preview surfaces.

UPDATE public.posted_songs
SET audio_url = 'https://assets.buzzbee.company/audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-previews/naipenda-kenya-preview30.m4a',
    preview_url = 'https://assets.buzzbee.company/audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-previews/naipenda-kenya-preview30.m4a',
    full_audio_url = 'private://audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-tracks/8de480bb-ff3a-4df1-8535-9be88ea7fa6a-master.flac',
    storage_path = 'audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-tracks/8de480bb-ff3a-4df1-8535-9be88ea7fa6a-master.flac'
WHERE id = '8de480bb-ff3a-4df1-8535-9be88ea7fa6a';

UPDATE public.posted_songs
SET audio_url = 'https://assets.buzzbee.company/audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-previews/nakupenda-preview30.m4a',
    preview_url = 'https://assets.buzzbee.company/audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-previews/nakupenda-preview30.m4a',
    full_audio_url = 'private://audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-tracks/8be1656b-397a-469e-ba96-0b4eb451d687-master.mp3',
    storage_path = 'audio-uploads/47deb6a9-5c59-4988-aa3b-371ec11fa952/artist-tracks/8be1656b-397a-469e-ba96-0b4eb451d687-master.mp3'
WHERE id = '8be1656b-397a-469e-ba96-0b4eb451d687';

UPDATE public.posted_songs
SET full_audio_url = NULL
WHERE id = '34662d32-8b8a-4952-bd11-dded5d52736c'
  AND COALESCE(storage_path, '') LIKE 'preview_only:%';

ALTER TABLE public.posted_songs
  DROP CONSTRAINT IF EXISTS posted_songs_full_audio_private_check;
ALTER TABLE public.posted_songs
  ADD CONSTRAINT posted_songs_full_audio_private_check
  CHECK (full_audio_url IS NULL OR full_audio_url LIKE 'private://%') NOT VALID;
ALTER TABLE public.posted_songs
  VALIDATE CONSTRAINT posted_songs_full_audio_private_check;

ALTER TABLE public.posted_songs
  DROP CONSTRAINT IF EXISTS posted_songs_video_private_check;
ALTER TABLE public.posted_songs
  ADD CONSTRAINT posted_songs_video_private_check
  CHECK (video_url IS NULL OR video_url LIKE 'private://%') NOT VALID;
ALTER TABLE public.posted_songs
  VALIDATE CONSTRAINT posted_songs_video_private_check;

ALTER TABLE public.music_distribution_audit
  ADD COLUMN IF NOT EXISTS media_type text NOT NULL DEFAULT 'audio',
  ADD COLUMN IF NOT EXISTS media_id uuid;

UPDATE public.music_distribution_audit
SET media_id = song_id
WHERE media_id IS NULL AND song_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS music_distribution_audit_media_created_idx
  ON public.music_distribution_audit (media_type, created_at DESC);
CREATE INDEX IF NOT EXISTS music_distribution_audit_media_id_idx
  ON public.music_distribution_audit (media_id);

CREATE OR REPLACE FUNCTION public.audit_music_distribution_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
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
    v_metadata := pg_catalog.jsonb_build_object('title', OLD.title, 'artist_name', OLD.artist_name);
  ELSIF TG_OP = 'INSERT' THEN
    v_action := 'submitted';
    v_song_id := NEW.id;
    v_artist_profile_id := NEW.user_id;
    v_new_status := NEW.moderation_status;
    v_new_active := NEW.is_active;
    v_metadata := pg_catalog.jsonb_build_object(
      'title', NEW.title, 'artist_name', NEW.artist_name,
      'has_audio_preview', NULLIF(NEW.audio_url, '') IS NOT NULL,
      'has_private_master', COALESCE(NEW.full_audio_url LIKE 'private://%', false),
      'has_video_master', COALESCE(NEW.video_url LIKE 'private://%', false)
    );
  ELSE
    IF NEW.is_active IS NOT DISTINCT FROM OLD.is_active
       AND NEW.moderation_status IS NOT DISTINCT FROM OLD.moderation_status THEN
      RETURN NEW;
    END IF;
    v_action := CASE
      WHEN NEW.moderation_status = 'pending' AND OLD.moderation_status IS DISTINCT FROM 'pending' THEN 'resubmitted'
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
    v_metadata := pg_catalog.jsonb_build_object(
      'title', NEW.title, 'artist_name', NEW.artist_name,
      'has_audio_preview', NULLIF(NEW.audio_url, '') IS NOT NULL,
      'has_private_master', COALESCE(NEW.full_audio_url LIKE 'private://%', false),
      'has_video_master', COALESCE(NEW.video_url LIKE 'private://%', false)
    );
  END IF;

  INSERT INTO public.music_distribution_audit (
    song_id, artist_profile_id, actor_user_id, action,
    old_moderation_status, new_moderation_status,
    old_is_active, new_is_active, metadata, media_type, media_id
  ) VALUES (
    v_song_id, v_artist_profile_id, auth.uid(), v_action,
    v_old_status, v_new_status, v_old_active, v_new_active,
    COALESCE(v_metadata, '{}'::jsonb), 'audio', v_song_id
  );

  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION public.audit_music_video_distribution_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
  v_id uuid;
  v_user_id uuid;
  v_action text;
  v_old_status text;
  v_new_status text;
  v_old_published boolean;
  v_new_published boolean;
  v_tags text[];
  v_caption text;
  v_post_type text;
  v_release_id uuid;
  v_has_media boolean;
  v_is_private boolean;
  v_metadata jsonb;
BEGIN
  IF TG_OP = 'DELETE' THEN
    v_id := OLD.id;
    v_user_id := OLD.user_id;
    v_old_status := OLD.moderation_status;
    v_old_published := OLD.is_published;
    v_tags := COALESCE(OLD.specialization_tags, ARRAY[]::text[]);
    v_caption := COALESCE(OLD.caption, '');
    v_post_type := OLD.post_type;
    v_release_id := OLD.music_release_id;
    v_has_media := NULLIF(OLD.media_url, '') IS NOT NULL;
    v_is_private := COALESCE(OLD.media_url LIKE 'private://%', false);
  ELSE
    v_id := NEW.id;
    v_user_id := NEW.user_id;
    v_new_status := NEW.moderation_status;
    v_new_published := NEW.is_published;
    v_tags := COALESCE(NEW.specialization_tags, ARRAY[]::text[]);
    v_caption := COALESCE(NEW.caption, '');
    v_post_type := NEW.post_type;
    v_release_id := NEW.music_release_id;
    v_has_media := NULLIF(NEW.media_url, '') IS NOT NULL;
    v_is_private := COALESCE(NEW.media_url LIKE 'private://%', false);
    IF TG_OP = 'UPDATE' THEN
      v_old_status := OLD.moderation_status;
      v_old_published := OLD.is_published;
    END IF;
  END IF;

  -- Song-linked video rows are already audited through posted_songs.
  IF v_release_id IS NOT NULL
     OR pg_catalog.lower(COALESCE(v_post_type, '')) <> 'video'
     OR NOT (
       v_tags @> ARRAY['#official_music_video']::text[]
       OR v_tags @> ARRAY['#artist_release']::text[]
       OR pg_catalog.strpos(pg_catalog.lower(v_caption), '#official_music_video') > 0
     ) THEN
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
  END IF;

  IF TG_OP = 'INSERT' THEN
    v_action := 'submitted';
  ELSIF TG_OP = 'DELETE' THEN
    v_action := 'deleted';
  ELSE
    IF NEW.moderation_status IS NOT DISTINCT FROM OLD.moderation_status
       AND NEW.is_published IS NOT DISTINCT FROM OLD.is_published
       AND NEW.media_url IS NOT DISTINCT FROM OLD.media_url THEN
      RETURN NEW;
    END IF;
    v_action := CASE
      WHEN NEW.moderation_status = 'pending' AND OLD.moderation_status IS DISTINCT FROM 'pending' THEN 'resubmitted'
      WHEN NEW.is_published = true AND OLD.is_published IS DISTINCT FROM true THEN 'approved'
      WHEN NEW.is_published = false AND OLD.is_published IS DISTINCT FROM false THEN 'held'
      WHEN NEW.media_url IS DISTINCT FROM OLD.media_url THEN 'asset_updated'
      ELSE 'moderation_changed'
    END;
  END IF;

  v_metadata := pg_catalog.jsonb_build_object(
    'post_type', v_post_type,
    'caption', pg_catalog.left(v_caption, 140),
    'has_video', v_has_media,
    'has_private_master', v_is_private,
    'music_release_id', v_release_id
  );

  INSERT INTO public.music_distribution_audit (
    song_id, artist_profile_id, actor_user_id, action,
    old_moderation_status, new_moderation_status,
    old_is_active, new_is_active, metadata, media_type, media_id
  ) VALUES (
    NULL, v_user_id, auth.uid(), v_action,
    v_old_status, v_new_status, v_old_published, v_new_published,
    COALESCE(v_metadata, '{}'::jsonb), 'video', v_id
  );

  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION public.enforce_private_music_video_asset()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = ''
AS $function$
DECLARE
  v_tags text[] := COALESCE(NEW.specialization_tags, ARRAY[]::text[]);
  v_caption text := COALESCE(NEW.caption, '');
BEGIN
  IF pg_catalog.lower(COALESCE(NEW.post_type, '')) = 'video'
     AND NEW.music_release_id IS NULL
     AND (
       v_tags @> ARRAY['#official_music_video']::text[]
       OR v_tags @> ARRAY['#artist_release']::text[]
       OR pg_catalog.strpos(pg_catalog.lower(v_caption), '#official_music_video') > 0
     )
     AND NULLIF(NEW.media_url, '') IS NOT NULL
     AND NEW.media_url NOT LIKE 'private://%' THEN
    RAISE EXCEPTION 'Official music video masters must be stored in private music storage'
      USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END;
$function$;

DROP TRIGGER IF EXISTS user_posts_music_distribution_audit ON public.user_posts;
CREATE TRIGGER user_posts_music_distribution_audit
AFTER INSERT OR UPDATE OR DELETE ON public.user_posts
FOR EACH ROW EXECUTE FUNCTION public.audit_music_video_distribution_change();

DROP TRIGGER IF EXISTS user_posts_private_music_video_asset ON public.user_posts;
CREATE TRIGGER user_posts_private_music_video_asset
BEFORE INSERT OR UPDATE OF media_url, post_type, specialization_tags, caption, music_release_id
ON public.user_posts
FOR EACH ROW EXECUTE FUNCTION public.enforce_private_music_video_asset();

REVOKE ALL ON FUNCTION public.audit_music_distribution_change() FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.audit_music_video_distribution_change() FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.enforce_private_music_video_asset() FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION public.can_view_song(p_song_id text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
  v_rec jsonb;
  v_user_id text;
  v_active boolean;
  v_status text;
BEGIN
  IF p_song_id IS NULL
     OR pg_catalog.btrim(p_song_id) = ''
     OR pg_catalog.to_regclass('public.posted_songs') IS NULL THEN
    RETURN false;
  END IF;

  SELECT pg_catalog.to_jsonb(ps)
    INTO v_rec
  FROM public.posted_songs AS ps
  WHERE ps.id::text = p_song_id
  LIMIT 1;

  IF v_rec IS NULL THEN
    RETURN false;
  END IF;

  v_user_id := v_rec->>'user_id';
  IF auth.uid() IS NOT NULL
     AND (public.is_banterlore_owner(v_user_id) OR public.is_platform_admin()) THEN
    RETURN true;
  END IF;

  IF v_user_id IS NOT NULL
     AND auth.uid() IS NOT NULL
     AND public.is_blocked_between_caller(v_user_id) THEN
    RETURN false;
  END IF;

  v_active := COALESCE((v_rec->>'is_active')::boolean, true);
  v_status := COALESCE(v_rec->>'moderation_status', 'approved');
  RETURN v_active AND v_status = 'approved';
END;
$function$;

REVOKE EXECUTE ON FUNCTION public.can_view_song(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.can_view_song(text) TO anon, authenticated, service_role;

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
SET search_path = ''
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
    RETURN pg_catalog.jsonb_build_object('success', false, 'error', 'unauthenticated');
  END IF;
  IF pg_catalog.lower(COALESCE(p_media_type, 'audio')) NOT IN ('audio', 'video') THEN
    RETURN pg_catalog.jsonb_build_object('success', false, 'error', 'invalid_media_type');
  END IF;

  SELECT id INTO v_viewer_profile_id
  FROM public.profiles
  WHERE user_id = v_user_id
  LIMIT 1;
  IF v_viewer_profile_id IS NULL THEN
    RETURN pg_catalog.jsonb_build_object('success', false, 'error', 'profile_not_found');
  END IF;

  v_is_video := pg_catalog.lower(COALESCE(p_media_type, 'audio')) = 'video';
  v_cost := CASE WHEN v_is_video THEN 4 ELSE 1 END;
  v_artist_share := CASE WHEN v_is_video THEN 3 ELSE 0.7 END;
  v_app_fee := CASE WHEN v_is_video THEN 1 ELSE 0.3 END;

  IF v_is_video THEN
    SELECT ps.user_id, NULLIF(ps.video_url, ''), COALESCE(ps.title, 'Music Video')
      INTO v_owner_profile_id, v_full_url, v_title
    FROM public.posted_songs AS ps
    WHERE ps.id = p_media_id
      AND COALESCE(ps.is_active, false) = true
      AND COALESCE(ps.moderation_status, 'pending') = 'approved'
      AND NULLIF(ps.video_url, '') LIKE 'private://%'
    LIMIT 1;

    IF NOT FOUND THEN
      SELECT up.user_id, NULLIF(up.media_url, ''), LEFT(COALESCE(up.caption, 'Music Video'), 60)
        INTO v_owner_profile_id, v_full_url, v_title
      FROM public.user_posts AS up
      WHERE up.id = p_media_id
        AND pg_catalog.lower(COALESCE(up.post_type, '')) = 'video'
        AND COALESCE(up.is_published, false) = true
        AND COALESCE(up.moderation_status, 'pending') = 'approved'
        AND NULLIF(up.media_url, '') LIKE 'private://%'
        AND (
          COALESCE(up.specialization_tags, ARRAY[]::text[]) @> ARRAY['#official_music_video']::text[]
          OR COALESCE(up.specialization_tags, ARRAY[]::text[]) @> ARRAY['#artist_release']::text[]
          OR pg_catalog.strpos(pg_catalog.lower(COALESCE(up.caption, '')), '#official_music_video') > 0
        )
      LIMIT 1;
    END IF;
  ELSE
    SELECT ps.user_id, NULLIF(ps.full_audio_url, ''), COALESCE(ps.title, 'Song')
      INTO v_owner_profile_id, v_full_url, v_title
    FROM public.posted_songs AS ps
    WHERE ps.id = p_media_id
      AND COALESCE(ps.is_active, false) = true
      AND COALESCE(ps.moderation_status, 'pending') = 'approved'
      AND NULLIF(ps.full_audio_url, '') LIKE 'private://%'
    LIMIT 1;
  END IF;

  IF v_full_url IS NULL OR v_owner_profile_id IS NULL THEN
    RETURN pg_catalog.jsonb_build_object('success', false, 'error', 'media_not_ready');
  END IF;

  SELECT p.user_id INTO v_owner_auth_user_id
  FROM public.profiles AS p
  WHERE p.id = v_owner_profile_id
  LIMIT 1;

  IF v_owner_profile_id = v_viewer_profile_id THEN
    RETURN pg_catalog.jsonb_build_object('success', true, 'owner_access', true, 'full_audio_url', v_full_url);
  END IF;

  SELECT balance INTO v_balance
  FROM public.wallets
  WHERE user_id = v_user_id
  FOR UPDATE;

  IF v_is_video THEN
    IF EXISTS (SELECT 1 FROM public.music_video_unlocks WHERE user_id = v_user_id AND post_id = p_media_id) THEN
      RETURN pg_catalog.jsonb_build_object('success', true, 'already_unlocked', true, 'full_audio_url', v_full_url);
    END IF;
  ELSE
    IF EXISTS (SELECT 1 FROM public.song_unlocks WHERE user_id = v_user_id AND song_id = p_media_id) THEN
      RETURN pg_catalog.jsonb_build_object('success', true, 'already_unlocked', true, 'full_audio_url', v_full_url);
    END IF;
  END IF;

  IF COALESCE(v_balance, 0) < v_cost THEN
    RETURN pg_catalog.jsonb_build_object('success', false, 'error', 'insufficient_coins', 'required', v_cost, 'balance', COALESCE(v_balance, 0));
  END IF;

  UPDATE public.wallets SET balance = balance - v_cost WHERE user_id = v_user_id;

  INSERT INTO public.coin_transactions (user_id, amount, transaction_type, description, status)
  VALUES (
    v_viewer_profile_id, -v_cost,
    CASE WHEN v_is_video THEN 'music_video_unlock' ELSE 'song_unlock' END,
    CASE WHEN v_is_video THEN 'Unlocked full music video: ' || v_title ELSE 'Unlocked full song: ' || v_title END,
    'completed'
  );

  IF v_owner_auth_user_id IS NOT NULL THEN
    UPDATE public.wallets
    SET balance = COALESCE(balance, 0) + v_artist_share
    WHERE user_id = v_owner_auth_user_id;
    IF NOT FOUND THEN
      INSERT INTO public.wallets (user_id, balance) VALUES (v_owner_auth_user_id, v_artist_share);
    END IF;
    INSERT INTO public.coin_transactions (user_id, amount, transaction_type, description, status)
    VALUES (
      v_owner_profile_id, v_artist_share, 'song_unlock_earning',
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
    ON CONFLICT (user_id, song_id) DO NOTHING;
  END IF;

  RETURN pg_catalog.jsonb_build_object(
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

CREATE OR REPLACE FUNCTION public.get_music_distribution_admin_report()
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
  v_report jsonb;
BEGIN
  IF NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Music distribution report access denied' USING ERRCODE = '42501';
  END IF;

  SELECT pg_catalog.jsonb_build_object(
    'generated_at', pg_catalog.now(),
    'songs', (
      SELECT pg_catalog.jsonb_build_object(
        'total', pg_catalog.count(*),
        'approved', pg_catalog.count(*) FILTER (WHERE COALESCE(is_active, false) AND COALESCE(moderation_status, 'approved') = 'approved'),
        'pending', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, 'pending') = 'pending'),
        'held', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, '') = 'held' OR COALESCE(is_active, false) = false),
        'private_masters', pg_catalog.count(*) FILTER (WHERE full_audio_url LIKE 'private://%'),
        'unprotected_masters', pg_catalog.count(*) FILTER (WHERE full_audio_url IS NOT NULL AND full_audio_url NOT LIKE 'private://%'),
        'preview_only', pg_catalog.count(*) FILTER (WHERE COALESCE(storage_path, '') LIKE 'preview_only:%')
      )
      FROM public.posted_songs
    ),
    'music_videos', (
      SELECT pg_catalog.jsonb_build_object(
        'total', pg_catalog.count(*),
        'published', pg_catalog.count(*) FILTER (WHERE is_published AND moderation_status = 'approved'),
        'pending', pg_catalog.count(*) FILTER (WHERE moderation_status = 'pending' OR NOT COALESCE(is_published, false)),
        'private_masters', pg_catalog.count(*) FILTER (WHERE media_url LIKE 'private://%'),
        'unprotected_masters', pg_catalog.count(*) FILTER (WHERE media_url IS NOT NULL AND media_url NOT LIKE 'private://%')
      )
      FROM public.user_posts
      WHERE pg_catalog.lower(COALESCE(post_type, '')) = 'video'
        AND music_release_id IS NULL
        AND (
          COALESCE(specialization_tags, ARRAY[]::text[]) @> ARRAY['#official_music_video']::text[]
          OR COALESCE(specialization_tags, ARRAY[]::text[]) @> ARRAY['#artist_release']::text[]
          OR pg_catalog.strpos(pg_catalog.lower(COALESCE(caption, '')), '#official_music_video') > 0
        )
    ),
    'song_unlocks', (SELECT pg_catalog.count(*) FROM public.song_unlocks),
    'video_unlocks', (SELECT pg_catalog.count(*) FROM public.music_video_unlocks),
    'audit', (
      SELECT pg_catalog.jsonb_build_object(
        'total', pg_catalog.count(*),
        'audio', pg_catalog.count(*) FILTER (WHERE media_type = 'audio'),
        'video', pg_catalog.count(*) FILTER (WHERE media_type = 'video'),
        'recent', COALESCE((
          SELECT pg_catalog.jsonb_agg(pg_catalog.jsonb_build_object(
            'action', recent.action,
            'media_type', recent.media_type,
            'media_id', recent.media_id,
            'old_status', recent.old_moderation_status,
            'new_status', recent.new_moderation_status,
            'old_published', recent.old_is_active,
            'new_published', recent.new_is_active,
            'metadata', recent.metadata,
            'created_at', recent.created_at
          ) ORDER BY recent.created_at DESC)
          FROM (
            SELECT action, media_type, media_id, old_moderation_status, new_moderation_status,
                   old_is_active, new_is_active, metadata, created_at
            FROM public.music_distribution_audit
            ORDER BY created_at DESC
            LIMIT 20
          ) AS recent
        ), '[]'::jsonb)
      )
      FROM public.music_distribution_audit
    )
  ) INTO v_report;

  RETURN v_report;
END;
$function$;

REVOKE ALL ON FUNCTION public.get_music_distribution_admin_report() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_music_distribution_admin_report() TO authenticated, service_role;

INSERT INTO public.music_distribution_audit (
  song_id, artist_profile_id, action, new_moderation_status, new_is_active,
  metadata, media_type, media_id
)
SELECT
  ps.id, ps.user_id, 'baseline_existing_release', ps.moderation_status, ps.is_active,
  pg_catalog.jsonb_build_object(
    'title', ps.title,
    'artist_name', ps.artist_name,
    'has_audio_preview', NULLIF(ps.audio_url, '') IS NOT NULL,
    'has_private_master', COALESCE(ps.full_audio_url LIKE 'private://%', false),
    'has_video_master', COALESCE(ps.video_url LIKE 'private://%', false)
  ),
  'audio', ps.id
FROM public.posted_songs AS ps
WHERE NOT EXISTS (
  SELECT 1 FROM public.music_distribution_audit AS audit
  WHERE audit.media_type = 'audio' AND audit.media_id = ps.id
);

INSERT INTO public.music_distribution_audit (
  artist_profile_id, action, new_moderation_status, new_is_active,
  metadata, media_type, media_id
)
SELECT
  up.user_id, 'baseline_existing_release', up.moderation_status, up.is_published,
  pg_catalog.jsonb_build_object(
    'post_type', up.post_type,
    'caption', pg_catalog.left(COALESCE(up.caption, ''), 140),
    'has_video', NULLIF(up.media_url, '') IS NOT NULL,
    'has_private_master', COALESCE(up.media_url LIKE 'private://%', false)
  ),
  'video', up.id
FROM public.user_posts AS up
WHERE up.music_release_id IS NULL
  AND pg_catalog.lower(COALESCE(up.post_type, '')) = 'video'
  AND (
    COALESCE(up.specialization_tags, ARRAY[]::text[]) @> ARRAY['#official_music_video']::text[]
    OR COALESCE(up.specialization_tags, ARRAY[]::text[]) @> ARRAY['#artist_release']::text[]
    OR pg_catalog.strpos(pg_catalog.lower(COALESCE(up.caption, '')), '#official_music_video') > 0
  )
  AND NOT EXISTS (
    SELECT 1 FROM public.music_distribution_audit AS audit
    WHERE audit.media_type = 'video' AND audit.media_id = up.id
  );
