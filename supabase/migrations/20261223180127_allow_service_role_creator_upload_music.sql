CREATE OR REPLACE FUNCTION public.record_post_music_usage()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_sound public.sounds%ROWTYPE;
  v_creator uuid;
  v_role text;
BEGIN
  IF NEW.sound_id IS NULL THEN
    RETURN NEW;
  END IF;

  v_creator := auth.uid();
  IF v_creator IS NULL THEN
    v_role := COALESCE(
      NULLIF(current_setting('request.jwt.claim.role', true), ''),
      NULLIF(current_setting('request.jwt.claims', true), '')::jsonb ->> 'role'
    );
    -- The trusted creator-upload-submit Edge Function uses the service role and
    -- records the ledger row itself with the verified end-user ID. Let that
    -- server-side path continue without a duplicate trigger insert.
    IF v_role = 'service_role' THEN
      RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Authenticated creator identity is required for music usage';
  END IF;

  SELECT * INTO v_sound
  FROM public.sounds
  WHERE id = NEW.sound_id
    AND is_banterlore_catalogue = true
    AND moderation_status = 'approved'
    AND rights_confirmed = true
    AND clip_start >= 0
    AND clip_end > clip_start
    AND clip_end - clip_start <= 30;

  IF NOT FOUND THEN
    RAISE EXCEPTION 'Soundtrack is not an approved Banterlore catalogue clip of 30 seconds or less';
  END IF;

  DELETE FROM public.post_music_usage
  WHERE post_id = NEW.id;

  INSERT INTO public.post_music_usage (
    post_id, creator_user_id, sound_id, artist_user_id,
    clip_start, clip_end, rights_confirmed_at
  ) VALUES (
    NEW.id, v_creator, v_sound.id, v_sound.artist_user_id,
    v_sound.clip_start, v_sound.clip_end, now()
  );

  RETURN NEW;
END;
$$;
