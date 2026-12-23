-- Include artist-linked music videos in the admin report and keep moderation
-- counts mutually exclusive (pending is not the same as held).
BEGIN;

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
        'held', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, '') = 'held'),
        'rejected', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, '') = 'rejected'),
        'private_masters', pg_catalog.count(*) FILTER (WHERE full_audio_url LIKE 'private://%'),
        'unprotected_masters', pg_catalog.count(*) FILTER (WHERE full_audio_url IS NOT NULL AND full_audio_url NOT LIKE 'private://%'),
        'preview_only', pg_catalog.count(*) FILTER (WHERE COALESCE(storage_path, '') LIKE 'preview_only:%'),
        'with_music_video', pg_catalog.count(*) FILTER (WHERE NULLIF(video_url, '') IS NOT NULL)
      )
      FROM public.posted_songs
    ),
    'music_videos', (
      SELECT pg_catalog.jsonb_build_object(
        'total', pg_catalog.count(*),
        'published', pg_catalog.count(*) FILTER (WHERE COALESCE(is_published, false) AND moderation_status = 'approved'),
        'pending', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, 'pending') = 'pending'),
        'held', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, '') = 'held'),
        'rejected', pg_catalog.count(*) FILTER (WHERE COALESCE(moderation_status, '') = 'rejected'),
        'private_masters', pg_catalog.count(*) FILTER (WHERE media_url LIKE 'private://%'),
        'unprotected_masters', pg_catalog.count(*) FILTER (WHERE media_url IS NOT NULL AND media_url NOT LIKE 'private://%'),
        'linked_releases', pg_catalog.count(*) FILTER (WHERE music_release_id IS NOT NULL)
      )
      FROM public.user_posts
      WHERE pg_catalog.lower(COALESCE(post_type, '')) = 'video'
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

-- Add baseline entries for artist-linked video feed items created by the
-- posted_songs synchronization trigger.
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
    'has_private_master', COALESCE(up.media_url LIKE 'private://%', false),
    'music_release_id', up.music_release_id
  ),
  'video', up.id
FROM public.user_posts AS up
WHERE up.music_release_id IS NOT NULL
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

COMMIT;
