-- Avoid updating a parent release while its linked video post is being
-- cascade-deleted. Direct video deletion still clears the parent's video_url.
BEGIN;

CREATE OR REPLACE FUNCTION public.cleanup_music_video_unlocks_on_post_delete()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
BEGIN
  IF OLD.music_release_id IS NOT NULL THEN
    DELETE FROM public.music_video_unlocks
    WHERE post_id = OLD.id;

    IF pg_catalog.pg_trigger_depth() <= 1 THEN
      UPDATE public.posted_songs
      SET video_url = NULL
      WHERE id = OLD.music_release_id
        AND video_url IS NOT DISTINCT FROM OLD.media_url;
    END IF;
  END IF;
  RETURN OLD;
END;
$function$;

REVOKE ALL ON FUNCTION public.cleanup_music_video_unlocks_on_post_delete() FROM PUBLIC, anon, authenticated;

COMMIT;
