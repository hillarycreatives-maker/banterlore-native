BEGIN;

CREATE OR REPLACE FUNCTION public.badge_get_standard_monetization_metrics(p_user_id uuid)
RETURNS TABLE(
  organic_views_90d bigint,
  lifetime_followers bigint,
  subscribers_30d bigint,
  subscribers_90d bigint,
  standard_eligible boolean
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path=''
AS $function$
  WITH owner_ids AS (
    SELECT p_user_id AS owner_id
    UNION
    SELECT p.id FROM public.profiles p WHERE p.user_id=p_user_id
  ),
  owned_content AS (
    SELECT up.id FROM public.user_posts up
    WHERE up.user_id IN (SELECT owner_id FROM owner_ids)
    UNION
    SELECT ps.id FROM public.posted_songs ps
    WHERE ps.user_id IN (SELECT owner_id FROM owner_ids)
  ),
  organic AS (
    SELECT COUNT(*) FILTER (
      WHERE pv.is_boosted IS FALSE
        AND pv.viewer_id IS NOT NULL
        AND pv.created_at>=now()-interval '90 days'
    )::bigint AS total
    FROM public.post_views pv
    WHERE pv.post_id IN (SELECT id FROM owned_content)
  ),
  followers AS (
    SELECT COUNT(*)::bigint AS total
    FROM public.follows f WHERE f.following_id IN (SELECT owner_id FROM owner_ids)
  ),
  subscribers AS (
    SELECT
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '30 days')::bigint AS total_30d,
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '90 days')::bigint AS total_90d
    FROM public.subscriptions s
    WHERE s.subscribed_to_id IN (SELECT owner_id FROM owner_ids)
  )
  SELECT o.total,f.total,s.total_30d,s.total_90d,
    (o.total>=100000 AND f.total>=5000 AND s.total_90d>=50)
  FROM organic o CROSS JOIN followers f CROSS JOIN subscribers s;
$function$;
REVOKE ALL ON FUNCTION public.badge_get_standard_monetization_metrics(uuid) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.badge_get_standard_monetization_metrics(uuid) TO service_role;

COMMIT;
