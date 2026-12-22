-- ============================================================================
-- BanterLore: Ensure song comments and song reposts create the same persistent
-- notifications as post comments/reposts. Existing triggers from
-- 20261119_fix_notifications_follows_and_realtime.sql call these functions.
-- ============================================================================
BEGIN;

CREATE OR REPLACE FUNCTION public.notify_on_new_comment()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $comment$
DECLARE
  v_actor_uid uuid;
  v_actor_name text;
  v_owner_raw uuid;
  v_owner_uid uuid;
  v_target_id uuid;
  v_is_song boolean := false;
  v_is_story boolean := false;
  v_snippet text;
  v_row_json jsonb;
  v_action_url text;
BEGIN
  v_row_json := to_jsonb(NEW);
  v_target_id := COALESCE(
    NULLIF(v_row_json->>'song_id', '')::uuid,
    NULLIF(v_row_json->>'post_id', '')::uuid,
    NULLIF(v_row_json->>'media_id', '')::uuid,
    NULLIF(v_row_json->>'story_id', '')::uuid
  );
  IF v_target_id IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_actor_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.user_id OR p.id = NEW.user_id
  LIMIT 1;

  v_actor_uid := COALESCE(v_actor_uid, NEW.user_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');
  v_snippet := left(regexp_replace(COALESCE(NEW.content, ''), '^\[photo:\d+\]\s*', ''), 80);

  IF to_regclass('public.user_posts') IS NOT NULL THEN
    SELECT up.user_id INTO v_owner_raw
    FROM public.user_posts up
    WHERE up.id = v_target_id
    LIMIT 1;
  END IF;

  IF v_owner_raw IS NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
    SELECT ps.user_id INTO v_owner_raw
    FROM public.posted_songs ps
    WHERE ps.id = v_target_id
    LIMIT 1;
    IF v_owner_raw IS NOT NULL THEN v_is_song := true; END IF;
  END IF;

  IF v_owner_raw IS NULL AND to_regclass('public.stories') IS NOT NULL THEN
    SELECT st.user_id INTO v_owner_raw
    FROM public.stories st
    WHERE st.id = v_target_id
    LIMIT 1;
    IF v_owner_raw IS NOT NULL THEN v_is_story := true; END IF;
  END IF;

  IF v_owner_raw IS NOT NULL THEN
    SELECT p.user_id INTO v_owner_uid
    FROM public.profiles p
    WHERE p.user_id = v_owner_raw OR p.id = v_owner_raw
    LIMIT 1;
    v_owner_uid := COALESCE(v_owner_uid, v_owner_raw);

    v_action_url := CASE
      WHEN v_is_story THEN '/story/' || v_target_id::text || '?actor=' || v_actor_uid::text
      WHEN v_is_song THEN '/post/' || v_target_id::text || '?type=song&actor=' || v_actor_uid::text
      ELSE '/post/' || v_target_id::text || '?actor=' || v_actor_uid::text
    END;

    PERFORM public.insert_social_alert(
      v_owner_uid,
      v_actor_uid,
      'comment',
      v_target_id::text,
      'New Comment',
      v_actor_name || ' commented on your ' ||
        CASE WHEN v_is_story THEN 'story' WHEN v_is_song THEN 'song' ELSE 'post' END ||
        CASE WHEN v_snippet <> '' THEN ': "' || v_snippet || '"' ELSE '' END,
      v_action_url,
      'comment_trg:' || COALESCE(NEW.id::text, gen_random_uuid()::text)
    );
  END IF;

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RAISE WARNING 'BanterLore comment notification trigger failed: %', SQLERRM;
  RETURN NEW;
END;
$comment$;

CREATE OR REPLACE FUNCTION public.notify_on_new_repost()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $repost$
DECLARE
  v_actor_uid uuid;
  v_actor_name text;
  v_owner_raw uuid;
  v_owner_uid uuid;
  v_target_id uuid;
  v_is_song boolean := false;
BEGIN
  v_target_id := COALESCE(NEW.song_id, NEW.post_id);
  IF v_target_id IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id,
         COALESCE(
           NULLIF(trim(p.display_name), ''),
           CASE WHEN NULLIF(trim(p.username), '') IS NOT NULL THEN '@' || trim(p.username) ELSE NULL END,
           'Someone'
         )
  INTO v_actor_uid, v_actor_name
  FROM public.profiles p
  WHERE p.user_id = NEW.user_id OR p.id = NEW.user_id
  LIMIT 1;

  v_actor_uid := COALESCE(v_actor_uid, NEW.user_id);
  v_actor_name := COALESCE(v_actor_name, 'Someone');

  IF NEW.song_id IS NOT NULL THEN
    IF to_regclass('public.posted_songs') IS NOT NULL THEN
      SELECT ps.user_id INTO v_owner_raw
      FROM public.posted_songs ps
      WHERE ps.id = NEW.song_id
      LIMIT 1;
    END IF;
    v_is_song := v_owner_raw IS NOT NULL;
  ELSE
    IF to_regclass('public.user_posts') IS NOT NULL THEN
      SELECT up.user_id INTO v_owner_raw
      FROM public.user_posts up
      WHERE up.id = NEW.post_id
      LIMIT 1;
    END IF;
    IF v_owner_raw IS NULL AND to_regclass('public.posted_songs') IS NOT NULL THEN
      SELECT ps.user_id INTO v_owner_raw
      FROM public.posted_songs ps
      WHERE ps.id = NEW.post_id
      LIMIT 1;
      IF v_owner_raw IS NOT NULL THEN v_is_song := true; END IF;
    END IF;
  END IF;

  IF v_owner_raw IS NULL THEN
    RETURN NEW;
  END IF;

  SELECT p.user_id INTO v_owner_uid
  FROM public.profiles p
  WHERE p.user_id = v_owner_raw OR p.id = v_owner_raw
  LIMIT 1;
  v_owner_uid := COALESCE(v_owner_uid, v_owner_raw);

  PERFORM public.insert_social_alert(
    v_owner_uid,
    v_actor_uid,
    'repost',
    v_target_id::text,
    'Post Reposted',
    v_actor_name || ' reposted your ' || CASE WHEN v_is_song THEN 'song' ELSE 'post' END,
    '/post/' || v_target_id::text || '?type=' || CASE WHEN v_is_song THEN 'song' ELSE 'post' END || '&actor=' || v_actor_uid::text,
    'repost_trg:' || v_actor_uid::text || ':' || v_target_id::text || ':' ||
      floor(extract(epoch from now()))::bigint::text
  );

  RETURN NEW;
EXCEPTION WHEN OTHERS THEN
  RAISE WARNING 'BanterLore repost notification trigger failed: %', SQLERRM;
  RETURN NEW;
END;
$repost$;

NOTIFY pgrst, 'reload schema';
COMMIT;
