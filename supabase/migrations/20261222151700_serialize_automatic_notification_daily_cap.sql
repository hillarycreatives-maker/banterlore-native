CREATE OR REPLACE FUNCTION public.sync_personal_social_alerts(p_watched_post_ids uuid[] DEFAULT ARRAY[]::uuid[])
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid := auth.uid();
  v_pid uuid;
  v_total_users integer := 1;
  v_created_alerts jsonb := '[]'::jsonb;
  v_post record;
  v_friend_post record;
  v_group record;
  v_notif_id uuid;
  v_dedupe text;
  v_title text;
  v_msg text;
  v_url text;
  v_today text := to_char(now() AT TIME ZONE 'UTC', 'YYYY-MM-DD');
  v_recent_auto_count integer := 0;
BEGIN
  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('generated', 0, 'created', '[]'::jsonb);
  END IF;

  SELECT p.user_id, p.id INTO v_uid, v_pid
  FROM public.profiles p
  WHERE p.user_id = v_uid OR p.id = v_uid
  LIMIT 1;

  v_uid := COALESCE(v_uid, auth.uid());

  -- Serialize per-user auto-alert generation so parallel devices cannot exceed the daily cap.
  PERFORM pg_advisory_xact_lock(hashtextextended('automatic-notifications:' || v_uid::text, 0));
  SELECT GREATEST(count(*)::integer, 1) INTO v_total_users FROM public.profiles;

  SELECT count(*)::int INTO v_recent_auto_count
  FROM public.user_notifications un
  JOIN public.notifications n ON n.id = un.notification_id
  WHERE un.user_id = v_uid
    AND n.event_type IN ('trend_alert', 'suggestion', 'daily_highlight')
    AND un.created_at > now() - interval '24 hours';

  -- 1. Unwatched Trending Post Alert (sender_id = v_post.author_uid, NEVER v_uid)
  IF v_recent_auto_count < 2 AND NOT public.is_notification_muted(v_uid, 'trend', NULL, NULL, NULL) THEN
    SELECT
      up.id,
      COALESCE(pr.user_id, up.user_id) AS author_uid,
      COALESCE(NULLIF(trim(pr.display_name), ''), NULLIF(trim(pr.username), ''), 'A creator') AS author_name,
      left(trim(COALESCE(up.caption, '')), 85) AS snippet,
      (
        ((COALESCE(up.likes_count, 0) * 3.0
          + COALESCE(up.comments_count, 0) * 4.0
          + COALESCE(up.shares_count, 0) * 5.0
          + COALESCE(up.views_count, 0) * 1.0
          + 1.5) / v_total_users::numeric)
        * (1.0 + 36.0 / GREATEST(EXTRACT(EPOCH FROM (now() - up.created_at)) / 3600.0, 1.0))
      ) AS score
    INTO v_post
    FROM public.user_posts up
    LEFT JOIN public.profiles pr ON pr.user_id = up.user_id OR pr.id = up.user_id
    WHERE COALESCE(up.moderation_status, 'approved') <> 'deleted'
      AND COALESCE(up.caption, '') <> '[deleted]'
      AND up.user_id <> v_uid
      AND (v_pid IS NULL OR up.user_id <> v_pid)
      AND COALESCE(pr.user_id, up.user_id) <> v_uid
      AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))
      AND NOT public.is_notification_muted(v_uid, 'trend', COALESCE(pr.user_id, up.user_id), up.id::text, NULL)
      AND NOT EXISTS (
        SELECT 1 FROM public.notifications n
        WHERE n.dedupe_key = ('trend_post:' || v_uid::text || ':' || up.id::text)
      )
    ORDER BY score DESC, up.created_at DESC
    LIMIT 1;

    IF v_post.id IS NOT NULL THEN
      v_dedupe := 'trend_post:' || v_uid::text || ':' || v_post.id::text;
      v_title := 'Trending on BanterLore';
      IF v_post.snippet <> '' THEN
        v_msg := v_post.author_name || ' is trending on BanterLore: "' || v_post.snippet || '". Tap to watch.';
      ELSE
        v_msg := v_post.author_name || ' has a trending post on BanterLore that you have not watched yet.';
      END IF;
      v_url := '/post/' || v_post.id::text;

      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, sender_id, dedupe_key
      )
      VALUES (
        v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
        'trend_alert', v_post.id::text,
        CASE WHEN v_post.author_uid IS DISTINCT FROM v_uid THEN v_post.author_uid ELSE NULL END,
        v_dedupe
      )
      ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
      RETURNING id INTO v_notif_id;

      IF v_notif_id IS NOT NULL THEN
        v_recent_auto_count := v_recent_auto_count + 1;
        INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
        VALUES (v_uid, v_notif_id, false, v_msg)
        ON CONFLICT (notification_id, user_id) DO NOTHING;

        v_created_alerts := v_created_alerts || jsonb_build_array(
          jsonb_build_object(
            'notification_id', v_notif_id,
            'title', v_title,
            'message', v_msg,
            'action_url', v_url,
            'event_type', 'trend_alert',
            'event_id', v_post.id::text
          )
        );
      END IF;
    END IF;
  END IF;

  -- Friend-activity alerts are intentionally disabled: only activity directed to the recipient account is notified.

  -- 3. Trending Public Group Suggestion (sender_id = NULL, NEVER v_uid)
  IF to_regclass('public.groups') IS NOT NULL
     AND to_regclass('public.group_members') IS NOT NULL
     AND v_recent_auto_count < 2
     AND NOT public.is_notification_muted(v_uid, 'suggest', NULL, NULL, NULL) THEN
    SELECT
      g.id,
      g.name,
      (SELECT count(*)::int FROM public.group_members gm WHERE gm.group_id = g.id) AS member_count
    INTO v_group
    FROM public.groups g
    WHERE COALESCE(to_jsonb(g)->>'is_private', 'false') <> 'true'
      AND NOT EXISTS (
        SELECT 1 FROM public.group_members gm
        WHERE gm.group_id = g.id
          AND (gm.user_id = v_uid OR (v_pid IS NOT NULL AND gm.user_id = v_pid))
      )
      AND NOT EXISTS (
        SELECT 1 FROM public.notifications n
        WHERE n.dedupe_key = ('suggest_group:' || v_uid::text || ':' || g.id::text)
      )
    ORDER BY member_count DESC, g.created_at DESC
    LIMIT 1;

    IF v_group.id IS NOT NULL THEN
      v_dedupe := 'suggest_group:' || v_uid::text || ':' || v_group.id::text;
      v_title := 'Trending Public Group on BanterLore';
      v_msg := 'Join "' || v_group.name || '" on BanterLore and connect with the community in Groups.';
      v_url := '/messages?group_invite=' || v_group.id::text;

      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, sender_id, dedupe_key
      )
      VALUES (
        v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
        'suggestion', v_group.id::text, NULL, v_dedupe
      )
      ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
      RETURNING id INTO v_notif_id;

      IF v_notif_id IS NOT NULL THEN
        v_recent_auto_count := v_recent_auto_count + 1;
        INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
        VALUES (v_uid, v_notif_id, false, v_msg)
        ON CONFLICT (notification_id, user_id) DO NOTHING;

        v_created_alerts := v_created_alerts || jsonb_build_array(
          jsonb_build_object(
            'notification_id', v_notif_id,
            'title', v_title,
            'message', v_msg,
            'action_url', v_url,
            'event_type', 'suggestion',
            'event_id', v_group.id::text
          )
        );
      END IF;
    END IF;
  END IF;

  -- 4. Daily Banter Highlight ("Time for a Laugh on BanterLore" -> ALWAYS opens Explore feed '/', sender_id = NULL)
  v_dedupe := 'daily_highlight:' || v_uid::text || ':' || v_today;
  IF v_recent_auto_count < 2
     AND NOT public.is_notification_muted(v_uid, 'daily_highlight', NULL, NULL, NULL)
     AND NOT EXISTS (
       SELECT 1 FROM public.notifications n WHERE n.dedupe_key = v_dedupe
     ) THEN
    v_title := 'Time for a Laugh on BanterLore';
    v_msg := 'Fresh comedy, trending stories, and creator banter you have not watched yet are waiting for you on BanterLore.';
    v_url := '/';

    INSERT INTO public.notifications (
      title, message, original_message, action_url, target_type, target_user_ids,
      event_type, event_id, sender_id, dedupe_key
    )
    VALUES (
      v_title, v_msg, v_msg, v_url, 'specific', ARRAY[v_uid],
      'daily_highlight', COALESCE(v_post.id::text, v_today), NULL, v_dedupe
    )
    ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
    RETURNING id INTO v_notif_id;

    IF v_notif_id IS NOT NULL THEN
      v_recent_auto_count := v_recent_auto_count + 1;
      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_uid, v_notif_id, false, v_msg)
      ON CONFLICT (notification_id, user_id) DO NOTHING;

      v_created_alerts := v_created_alerts || jsonb_build_array(
        jsonb_build_object(
          'notification_id', v_notif_id,
          'title', v_title,
          'message', v_msg,
          'action_url', v_url,
          'event_type', 'daily_highlight',
          'event_id', COALESCE(v_post.id::text, v_today)
        )
      );
    END IF;
  END IF;

  RETURN jsonb_build_object(
    'total_users', v_total_users,
    'generated', jsonb_array_length(v_created_alerts),
    'created', v_created_alerts
  );
END;
$function$

