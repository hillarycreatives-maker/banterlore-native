BEGIN;

-- Monetization eligibility is based on only the three published milestones:
-- 100,000 organic views in 90 days, 5,000 lifetime followers, and 50 subscribers in 90 days.
-- Keep subscribers_30d in the return payload for older clients; new clients should read subscribers_90d.
DROP FUNCTION IF EXISTS public.get_creator_monetizable_view_count();

CREATE FUNCTION public.get_creator_monetizable_view_count()
RETURNS TABLE(
  is_eligible boolean,
  organic_views_90d bigint,
  lifetime_followers bigint,
  subscribers_30d bigint,
  subscribers_90d bigint,
  monetizable_views bigint
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
  WITH identity AS (
    SELECT auth.uid() AS user_id
  ),
  organic AS (
    SELECT COALESCE((SELECT gc.organic_views FROM public.get_creator_view_counts() gc), 0)::bigint AS views
  ),
  followers AS (
    SELECT COUNT(*)::bigint AS total
    FROM public.follows f, identity i
    WHERE f.following_id = i.user_id
  ),
  subscribers AS (
    SELECT
      COUNT(*) FILTER (WHERE s.created_at >= now() - interval '30 days')::bigint AS total_30d,
      COUNT(*) FILTER (WHERE s.created_at >= now() - interval '90 days')::bigint AS total_90d
    FROM public.subscriptions s, identity i
    WHERE s.subscribed_to_id = i.user_id
  ),
  eligibility AS (
    SELECT
      (o.views >= 100000 AND f.total >= 5000 AND s.total_90d >= 50) AS eligible,
      o.views,
      f.total AS follower_total,
      s.total_30d AS subscribers_30d_total,
      s.total_90d AS subscribers_90d_total
    FROM organic o
    CROSS JOIN followers f
    CROSS JOIN subscribers s
  ),
  paid AS (
    SELECT COUNT(*)::bigint AS total
    FROM (
      SELECT
        v.content_id,
        COALESCE(v.viewer_id::text, v.device_id, 'anonymous') AS viewer_key,
        date_bin(interval '30 minutes', v.created_at, timestamptz '2000-01-01 00:00:00+00') AS repeat_window
      FROM public.video_view_events v, identity i
      WHERE v.owner_id = i.user_id
        AND v.watch_seconds >= 30
        AND v.is_boosted IS FALSE
        AND (v.viewer_id IS NOT NULL OR v.device_id IS NOT NULL)
      GROUP BY
        v.content_id,
        COALESCE(v.viewer_id::text, v.device_id, 'anonymous'),
        date_bin(interval '30 minutes', v.created_at, timestamptz '2000-01-01 00:00:00+00')
    ) distinct_paid_windows
  )
  SELECT
    e.eligible,
    e.views,
    e.follower_total,
    e.subscribers_30d_total,
    e.subscribers_90d_total,
    CASE WHEN e.eligible THEN p.total ELSE NULL END
  FROM eligibility e
  CROSS JOIN paid p;
$function$;

REVOKE ALL ON FUNCTION public.get_creator_monetizable_view_count() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_creator_monetizable_view_count() TO authenticated, service_role;

COMMENT ON FUNCTION public.get_creator_monetizable_view_count() IS
  'Content Monetization eligibility: 100,000 organic views in 90 days, 5,000 lifetime followers, and 50 subscribers in 90 days. Boosted views and watch hours are not eligibility milestones.';

COMMIT;
