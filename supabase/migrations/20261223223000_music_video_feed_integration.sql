-- Connect artist music-video releases to the normal video feed while retaining
-- one moderation decision in posted_songs.
BEGIN;

ALTER TABLE public.user_posts
  ADD COLUMN IF NOT EXISTS music_release_id uuid;

DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1
    FROM pg_constraint
    WHERE conname = 'user_posts_music_release_id_fkey'
      AND conrelid = 'public.user_posts'::regclass
  ) THEN
    ALTER TABLE public.user_posts
      ADD CONSTRAINT user_posts_music_release_id_fkey
      FOREIGN KEY (music_release_id)
      REFERENCES public.posted_songs(id)
      ON DELETE CASCADE;
  END IF;
END
$$;

CREATE UNIQUE INDEX IF NOT EXISTS user_posts_music_release_id_unique
  ON public.user_posts(music_release_id)
  WHERE music_release_id IS NOT NULL;

CREATE OR REPLACE FUNCTION public.sync_music_video_feed_post()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
BEGIN
  IF NULLIF(BTRIM(COALESCE(NEW.video_url, '')), '') IS NULL THEN
    DELETE FROM public.user_posts
    WHERE music_release_id = NEW.id;
    RETURN NEW;
  END IF;

  INSERT INTO public.user_posts (
    user_id,
    post_type,
    media_url,
    caption,
    specialization_tags,
    moderation_status,
    is_published,
    music_release_id
  ) VALUES (
    NEW.user_id,
    'video',
    NEW.video_url,
    COALESCE(NULLIF(BTRIM(NEW.title), ''), 'Official Music Video') || ' (Official Music Video)',
    ARRAY['#official_music_video', '#artist_release']::text[],
    COALESCE(NEW.moderation_status, 'pending'),
    COALESCE(NEW.is_active, false),
    NEW.id
  )
  ON CONFLICT (music_release_id) WHERE music_release_id IS NOT NULL
  DO UPDATE SET
    user_id = EXCLUDED.user_id,
    post_type = 'video',
    media_url = EXCLUDED.media_url,
    caption = EXCLUDED.caption,
    specialization_tags = EXCLUDED.specialization_tags,
    moderation_status = EXCLUDED.moderation_status,
    is_published = EXCLUDED.is_published;

  RETURN NEW;
END;
$function$;

REVOKE ALL ON FUNCTION public.sync_music_video_feed_post() FROM PUBLIC, anon, authenticated;

DROP TRIGGER IF EXISTS posted_songs_sync_music_video_feed ON public.posted_songs;
CREATE TRIGGER posted_songs_sync_music_video_feed
  AFTER INSERT OR UPDATE ON public.posted_songs
  FOR EACH ROW
  EXECUTE FUNCTION public.sync_music_video_feed_post();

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

    UPDATE public.posted_songs
    SET video_url = NULL
    WHERE id = OLD.music_release_id
      AND video_url IS NOT DISTINCT FROM OLD.media_url;
  END IF;
  RETURN OLD;
END;
$function$;

REVOKE ALL ON FUNCTION public.cleanup_music_video_unlocks_on_post_delete() FROM PUBLIC, anon, authenticated;

DROP TRIGGER IF EXISTS user_posts_cleanup_music_video_unlocks ON public.user_posts;
CREATE TRIGGER user_posts_cleanup_music_video_unlocks
  AFTER DELETE ON public.user_posts
  FOR EACH ROW
  EXECUTE FUNCTION public.cleanup_music_video_unlocks_on_post_delete();

-- Backfill any artist music videos that were already present before this integration.
INSERT INTO public.user_posts (
  user_id, post_type, media_url, caption, specialization_tags,
  moderation_status, is_published, music_release_id
)
SELECT
  ps.user_id,
  'video',
  ps.video_url,
  COALESCE(NULLIF(BTRIM(ps.title), ''), 'Official Music Video') || ' (Official Music Video)',
  ARRAY['#official_music_video', '#artist_release']::text[],
  COALESCE(ps.moderation_status, 'pending'),
  COALESCE(ps.is_active, false),
  ps.id
FROM public.posted_songs ps
WHERE NULLIF(BTRIM(COALESCE(ps.video_url, '')), '') IS NOT NULL
ON CONFLICT (music_release_id) WHERE music_release_id IS NOT NULL
DO UPDATE SET
  media_url = EXCLUDED.media_url,
  caption = EXCLUDED.caption,
  specialization_tags = EXCLUDED.specialization_tags,
  moderation_status = EXCLUDED.moderation_status,
  is_published = EXCLUDED.is_published;

COMMIT;
