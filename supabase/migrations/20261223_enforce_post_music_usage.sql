-- Enforce catalogue rights atomically whenever a post attaches a soundtrack.
CREATE OR REPLACE FUNCTION public.record_post_music_usage()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_sound public.sounds%ROWTYPE;
  v_creator uuid;
BEGIN
  IF NEW.sound_id IS NULL THEN
    RETURN NEW;
  END IF;

  v_creator := auth.uid();
  IF v_creator IS NULL THEN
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

DROP TRIGGER IF EXISTS trg_record_post_music_usage ON public.user_posts;
CREATE TRIGGER trg_record_post_music_usage
AFTER INSERT OR UPDATE OF sound_id ON public.user_posts
FOR EACH ROW
WHEN (NEW.sound_id IS NOT NULL)
EXECUTE FUNCTION public.record_post_music_usage();
