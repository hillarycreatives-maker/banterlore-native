-- Keep web and native artist upload paths aligned with the moderation gate.
-- A creator may replace media on their own release, but the replacement is
-- automatically returned to pending review rather than silently republished.
BEGIN;

CREATE OR REPLACE FUNCTION public.enforce_posted_song_moderation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
BEGIN
  IF auth.uid() IS NULL OR public.is_platform_admin() THEN
    IF TG_OP = 'UPDATE'
       AND auth.uid() IS NOT NULL
       AND public.is_platform_admin()
       AND NEW.is_active IS DISTINCT FROM OLD.is_active THEN
      NEW.moderation_status := CASE WHEN NEW.is_active THEN 'approved' ELSE 'held' END;
    END IF;
    RETURN NEW;
  END IF;

  IF TG_OP = 'INSERT' THEN
    NEW.is_active := false;
    NEW.moderation_status := 'pending';
    RETURN NEW;
  END IF;

  IF NEW.is_active IS DISTINCT FROM OLD.is_active
     OR NEW.moderation_status IS DISTINCT FROM OLD.moderation_status THEN
    RAISE EXCEPTION 'Only Banterlore moderators can change music publication status'
      USING ERRCODE = '42501';
  END IF;

  IF NEW.audio_url IS DISTINCT FROM OLD.audio_url
     OR NEW.full_audio_url IS DISTINCT FROM OLD.full_audio_url
     OR NEW.video_url IS DISTINCT FROM OLD.video_url
     OR NEW.image_url IS DISTINCT FROM OLD.image_url
     OR NEW.storage_path IS DISTINCT FROM OLD.storage_path THEN
    NEW.is_active := false;
    NEW.moderation_status := 'pending';
  END IF;

  RETURN NEW;
END;
$function$;

-- Re-submissions are distinct from moderator holds in the audit history.
CREATE OR REPLACE FUNCTION public.audit_music_distribution_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $function$
DECLARE
  v_action text;
  v_song_id uuid;
  v_artist_profile_id uuid;
  v_old_status text;
  v_new_status text;
  v_old_active boolean;
  v_new_active boolean;
  v_metadata jsonb;
BEGIN
  IF TG_OP = 'DELETE' THEN
    v_action := 'deleted';
    v_song_id := OLD.id;
    v_artist_profile_id := OLD.user_id;
    v_old_status := OLD.moderation_status;
    v_old_active := OLD.is_active;
    v_metadata := jsonb_build_object('title', OLD.title, 'artist_name', OLD.artist_name);
  ELSIF TG_OP = 'INSERT' THEN
    v_action := 'submitted';
    v_song_id := NEW.id;
    v_artist_profile_id := NEW.user_id;
    v_new_status := NEW.moderation_status;
    v_new_active := NEW.is_active;
    v_metadata := jsonb_build_object('title', NEW.title, 'artist_name', NEW.artist_name, 'has_audio', NULLIF(NEW.audio_url, '') IS NOT NULL, 'has_video', NULLIF(NEW.video_url, '') IS NOT NULL);
  ELSE
    IF NEW.is_active IS NOT DISTINCT FROM OLD.is_active
       AND NEW.moderation_status IS NOT DISTINCT FROM OLD.moderation_status THEN
      RETURN NEW;
    END IF;
    v_action := CASE
      WHEN NEW.moderation_status = 'pending' AND OLD.moderation_status IS DISTINCT FROM 'pending' THEN 'resubmitted'
      WHEN NEW.is_active = true AND OLD.is_active IS DISTINCT FROM true THEN 'approved'
      WHEN NEW.is_active = false AND OLD.is_active IS DISTINCT FROM false THEN 'held'
      ELSE 'moderation_changed'
    END;
    v_song_id := NEW.id;
    v_artist_profile_id := NEW.user_id;
    v_old_status := OLD.moderation_status;
    v_new_status := NEW.moderation_status;
    v_old_active := OLD.is_active;
    v_new_active := NEW.is_active;
    v_metadata := jsonb_build_object('title', NEW.title, 'artist_name', NEW.artist_name);
  END IF;

  INSERT INTO public.music_distribution_audit (
    song_id, artist_profile_id, actor_user_id, action,
    old_moderation_status, new_moderation_status,
    old_is_active, new_is_active, metadata
  ) VALUES (
    v_song_id, v_artist_profile_id, auth.uid(), v_action,
    v_old_status, v_new_status, v_old_active, v_new_active, COALESCE(v_metadata, '{}'::jsonb)
  );

  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END;
$function$;

COMMIT;
