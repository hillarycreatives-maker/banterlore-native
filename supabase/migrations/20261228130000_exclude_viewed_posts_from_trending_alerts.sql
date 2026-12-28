-- Make server-generated trending alerts respect the recipient's persisted post-view history.
-- This migration updates the deployed function definition without replacing its other
-- notification caps, mute rules, or deduplication behavior.
DO $$
DECLARE
  v_def text;
  v_old text := 'AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))';
  v_new text := 'AND (p_watched_post_ids IS NULL OR NOT (up.id = ANY(p_watched_post_ids)))
      AND NOT EXISTS (
        SELECT 1
        FROM public.post_views pv
        WHERE pv.post_id = up.id
          AND (pv.viewer_id = v_uid OR (v_pid IS NOT NULL AND pv.viewer_id = v_pid))
      )';
BEGIN
  SELECT pg_get_functiondef(
    'public.sync_personal_social_alerts(uuid[])'::regprocedure
  ) INTO v_def;

  IF position(v_old IN v_def) = 0 THEN
    RAISE EXCEPTION 'Trending alert watched-post filter changed; review migration';
  END IF;

  EXECUTE replace(v_def, v_old, v_new);
END $$;
