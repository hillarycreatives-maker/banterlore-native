-- Monetization eligibility is based on organic views from signed-in viewers only.
-- Anonymous/device-only views remain in total traffic but do not qualify creators.
CREATE OR REPLACE FUNCTION public.get_creator_view_counts()
RETURNS TABLE(total_views bigint, organic_views bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $function$
  WITH owned_content AS (
    SELECT up.id, up.views_count AS stored_views, NULL::bigint AS song_plays, NULL::bigint AS song_views
    FROM public.user_posts up
    WHERE up.user_id = auth.uid()
    UNION ALL
    SELECT ps.id, NULL::bigint, ps.plays_count, ps.view_count::bigint
    FROM public.posted_songs ps
    WHERE ps.user_id = auth.uid()
  ),
  per_content AS (
    SELECT
      oc.id,
      GREATEST(
        COALESCE(oc.stored_views, 0),
        COALESCE(oc.song_plays, 0),
        COALESCE(oc.song_views, 0),
        COALESCE(v.total_count, 0)
      )::bigint AS total_count,
      COALESCE(v.organic_count, 0)::bigint AS organic_count
    FROM owned_content oc
    LEFT JOIN LATERAL (
      SELECT
        COUNT(*)::bigint AS total_count,
        COUNT(*) FILTER (
          WHERE pv.is_boosted IS FALSE
            AND pv.viewer_id IS NOT NULL
            AND pv.created_at >= now() - interval '90 days'
        )::bigint AS organic_count
      FROM public.post_views pv
      WHERE pv.post_id = oc.id
    ) v ON TRUE
  )
  SELECT
    COALESCE(SUM(pc.total_count), 0)::bigint,
    COALESCE(SUM(pc.organic_count), 0)::bigint
  FROM per_content pc;
$function$;

CREATE OR REPLACE FUNCTION public.get_creator_daily_analytics(p_days integer DEFAULT 90)
RETURNS TABLE(activity_day date, organic_views bigint, boosted_views bigint, new_followers bigint, new_subscribers bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $function$
  WITH bounds AS (
    SELECT
      (now() AT TIME ZONE 'UTC')::date AS today_utc,
      GREATEST(1, LEAST(COALESCE(p_days, 90), 3650)) AS days
  ),
  owner_ids AS (
    SELECT auth.uid() AS owner_id
    UNION
    SELECT p.id FROM public.profiles p WHERE p.user_id = auth.uid()
  ),
  calendar AS (
    SELECT generate_series(
      (SELECT today_utc - (days - 1) FROM bounds),
      (SELECT today_utc FROM bounds),
      interval '1 day'
    )::date AS activity_day
  ),
  views AS (
    SELECT
      (pv.created_at AT TIME ZONE 'UTC')::date AS activity_day,
      COUNT(*) FILTER (
        WHERE pv.is_boosted = false AND pv.viewer_id IS NOT NULL
      )::bigint AS organic_views,
      COUNT(*) FILTER (
        WHERE pv.is_boosted = true AND pv.viewer_id IS NOT NULL
      )::bigint AS boosted_views
    FROM public.post_views pv
    WHERE pv.owner_id IN (SELECT owner_id FROM owner_ids)
      AND pv.created_at >= (
        SELECT (today_utc - (days - 1))::timestamp AT TIME ZONE 'UTC' FROM bounds
      )
    GROUP BY 1
  ),
  audience AS (
    SELECT
      (e.created_at AT TIME ZONE 'UTC')::date AS activity_day,
      SUM(CASE WHEN e.audience_type = 'follower' AND e.action = 'joined' THEN 1
               WHEN e.audience_type = 'follower' AND e.action = 'left' THEN -1 ELSE 0 END)::bigint AS new_followers,
      SUM(CASE WHEN e.audience_type = 'subscriber' AND e.action = 'joined' THEN 1
               WHEN e.audience_type = 'subscriber' AND e.action = 'left' THEN -1 ELSE 0 END)::bigint AS new_subscribers
    FROM public.creator_audience_events e
    WHERE e.creator_id IN (SELECT owner_id FROM owner_ids)
      AND e.created_at >= (
        SELECT (today_utc - (days - 1))::timestamp AT TIME ZONE 'UTC' FROM bounds
      )
    GROUP BY 1
  )
  SELECT
    c.activity_day,
    COALESCE(v.organic_views, 0)::bigint,
    COALESCE(v.boosted_views, 0)::bigint,
    COALESCE(a.new_followers, 0)::bigint,
    COALESCE(a.new_subscribers, 0)::bigint
  FROM calendar c
  LEFT JOIN views v USING (activity_day)
  LEFT JOIN audience a USING (activity_day)
  ORDER BY c.activity_day;
$function$;
