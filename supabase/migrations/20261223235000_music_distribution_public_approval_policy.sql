-- Public catalogue reads must independently require an approved release.
-- Owner and administrator access remains covered by their separate RLS policies.
BEGIN;

DROP POLICY IF EXISTS posted_songs_public_read_distributed ON public.posted_songs;

CREATE POLICY posted_songs_public_read_distributed
  ON public.posted_songs
  FOR SELECT
  TO public
  USING (
    (
      COALESCE(is_active, false) = true
      AND COALESCE(moderation_status, 'pending') = 'approved'
      AND NULLIF(BTRIM(COALESCE(audio_url, '')), '') IS NOT NULL
    )
    OR user_id = auth.uid()
    OR EXISTS (
      SELECT 1
      FROM public.profiles AS p
      WHERE p.user_id = auth.uid()
        AND p.id = posted_songs.user_id
    )
  );

COMMIT;
