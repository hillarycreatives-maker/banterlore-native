-- ============================================================================
-- BanterLore: notify followers when a song draft becomes published.
-- The original trigger only ran after INSERT, while the artist publish flow
-- commonly changes an existing draft with UPDATE is_active=true.
-- The notification outbox will deliver the resulting user_notifications rows
-- as push notifications automatically.
-- ============================================================================

BEGIN;

DO $$
BEGIN
  IF to_regclass('public.posted_songs') IS NOT NULL
     AND to_regprocedure('public.notify_followers_on_new_song()') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_notify_followers_on_new_song ON public.posted_songs;

    CREATE TRIGGER trg_notify_followers_on_new_song
      AFTER INSERT OR UPDATE OF is_active
      ON public.posted_songs
      FOR EACH ROW
      WHEN (COALESCE(NEW.is_active, false) = true)
      EXECUTE FUNCTION public.notify_followers_on_new_song();
  END IF;
END
$$;

COMMIT;
