-- Official Banterlore music catalogue clips and auditable post usage.
BEGIN;

ALTER TABLE public.sounds
  ADD COLUMN IF NOT EXISTS artist_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  ADD COLUMN IF NOT EXISTS source_track_id uuid,
  ADD COLUMN IF NOT EXISTS is_banterlore_catalogue boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS moderation_status text NOT NULL DEFAULT 'pending',
  ADD COLUMN IF NOT EXISTS rights_confirmed boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS clip_start numeric NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS clip_end numeric NOT NULL DEFAULT 30,
  ADD COLUMN IF NOT EXISTS requires_unlock boolean NOT NULL DEFAULT false;

ALTER TABLE public.sounds
  ADD CONSTRAINT sounds_catalogue_clip_duration_check
  CHECK (clip_start >= 0 AND clip_end > clip_start AND clip_end - clip_start <= 30);

CREATE INDEX IF NOT EXISTS sounds_approved_catalogue_idx
  ON public.sounds (created_at DESC)
  WHERE is_banterlore_catalogue = true
    AND moderation_status = 'approved'
    AND rights_confirmed = true;

CREATE TABLE IF NOT EXISTS public.post_music_usage (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  post_id uuid NOT NULL REFERENCES public.user_posts(id) ON DELETE CASCADE,
  creator_user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  sound_id uuid NOT NULL REFERENCES public.sounds(id) ON DELETE RESTRICT,
  artist_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  clip_start numeric NOT NULL,
  clip_end numeric NOT NULL,
  rights_confirmed_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT post_music_usage_clip_duration_check
    CHECK (clip_start >= 0 AND clip_end > clip_start AND clip_end - clip_start <= 30),
  CONSTRAINT post_music_usage_post_sound_unique UNIQUE (post_id, sound_id)
);

ALTER TABLE public.post_music_usage ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.post_music_usage FROM anon, authenticated;
GRANT SELECT, INSERT ON public.post_music_usage TO authenticated;

DROP POLICY IF EXISTS "Public sounds are viewable by everyone" ON public.sounds;
CREATE POLICY sounds_approved_catalogue_read
  ON public.sounds FOR SELECT TO anon, authenticated
  USING (
    (is_banterlore_catalogue = true AND moderation_status = 'approved'
      AND rights_confirmed = true AND clip_end - clip_start <= 30)
    OR (auth.uid() IS NOT NULL AND artist_user_id = auth.uid())
  );

CREATE POLICY post_music_usage_creator_insert
  ON public.post_music_usage FOR INSERT TO authenticated
  WITH CHECK (
    creator_user_id = auth.uid()
    AND EXISTS (
      SELECT 1 FROM public.user_posts p
      WHERE p.id = post_id AND (p.user_id = auth.uid() OR EXISTS (
        SELECT 1 FROM public.profiles pr
        WHERE pr.id = p.user_id AND pr.user_id = auth.uid()
      ))
    )
    AND EXISTS (
      SELECT 1 FROM public.sounds s
      WHERE s.id = sound_id AND s.is_banterlore_catalogue = true
        AND s.moderation_status = 'approved' AND s.rights_confirmed = true
        AND s.clip_end - s.clip_start <= 30
        AND s.artist_user_id IS NOT DISTINCT FROM artist_user_id
    )
    AND clip_start >= 0 AND clip_end > clip_start AND clip_end - clip_start <= 30
  );

CREATE POLICY post_music_usage_creator_read
  ON public.post_music_usage FOR SELECT TO authenticated
  USING (creator_user_id = auth.uid() OR artist_user_id = auth.uid()
    OR public.is_platform_admin());

COMMIT;
