-- Record music-video events separately even when the video belongs to a
-- posted_songs release. The parent audio release and its video are distinct
-- media assets and both need an audit trail.
BEGIN;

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

  IF pg_catalog.lower(COALESCE(v_post_type, '')) <> 'video'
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

REVOKE ALL ON FUNCTION public.audit_music_video_distribution_change() FROM PUBLIC, anon, authenticated;

COMMIT;
