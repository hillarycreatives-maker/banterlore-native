-- Ensure the Music Artist Hub can review releases that are pending or held.
-- Artists already have an own-row policy; this adds visibility for platform admins only.
BEGIN;

DROP POLICY IF EXISTS posted_songs_admin_read ON public.posted_songs;
CREATE POLICY posted_songs_admin_read
  ON public.posted_songs
  FOR SELECT
  TO authenticated
  USING (public.is_platform_admin());

COMMIT;
