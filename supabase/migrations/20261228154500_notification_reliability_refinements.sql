BEGIN;

-- Keep verification-grant notices idempotent per recipient.
WITH ranked_verified_notices AS (
  SELECT n.id,
         n.target_user_ids[1] AS recipient_id,
         row_number() OVER (
           PARTITION BY n.target_user_ids[1]
           ORDER BY n.created_at ASC NULLS LAST, n.id ASC
         ) AS rn
  FROM public.notifications n
  WHERE lower(COALESCE(n.event_type, '')) = 'verification_granted'
    AND lower(COALESCE(n.target_type, '')) = 'specific'
    AND COALESCE(array_length(n.target_user_ids, 1), 0) = 1
)
UPDATE public.notifications n
SET dedupe_key = 'verified_badge_user_' || ranked.recipient_id::text
FROM ranked_verified_notices ranked
WHERE n.id = ranked.id
  AND ranked.rn = 1
  AND NOT EXISTS (
    SELECT 1
    FROM public.notifications existing
    WHERE existing.dedupe_key = 'verified_badge_user_' || ranked.recipient_id::text
      AND existing.id <> ranked.id
  );

CREATE OR REPLACE FUNCTION public.enforce_single_verification_notice_per_user()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $function$
BEGIN
  IF lower(COALESCE(NEW.event_type, '')) = 'verification_granted'
     AND lower(COALESCE(NEW.target_type, '')) = 'specific'
     AND COALESCE(array_length(NEW.target_user_ids, 1), 0) = 1 THEN
    NEW.dedupe_key := 'verified_badge_user_' || NEW.target_user_ids[1]::text;
  END IF;
  RETURN NEW;
END;
$function$;

DROP TRIGGER IF EXISTS trg_enforce_single_verification_notice_per_user ON public.notifications;
CREATE TRIGGER trg_enforce_single_verification_notice_per_user
  BEFORE INSERT OR UPDATE OF event_type, target_type, target_user_ids, dedupe_key
  ON public.notifications
  FOR EACH ROW
  EXECUTE FUNCTION public.enforce_single_verification_notice_per_user();

REVOKE ALL ON FUNCTION public.enforce_single_verification_notice_per_user() FROM PUBLIC, anon, authenticated;

-- The live production dispatcher uses notification_push_queue (not
-- push_notification_outbox). Reservations are keyed by its queue row id.
CREATE TABLE IF NOT EXISTS public.notification_push_actor_reservations (
  queue_id uuid PRIMARY KEY
    REFERENCES public.notification_push_queue(id) ON DELETE CASCADE,
  recipient_id uuid NOT NULL,
  actor_id uuid NOT NULL,
  reserved_at timestamptz NOT NULL DEFAULT now(),
  status text NOT NULL DEFAULT 'reserved'
    CHECK (status IN ('reserved', 'sent', 'released')),
  completed_at timestamptz
);

CREATE INDEX IF NOT EXISTS idx_notification_push_actor_reservations_recent
  ON public.notification_push_actor_reservations (recipient_id, actor_id, reserved_at DESC)
  WHERE status IN ('reserved', 'sent');

ALTER TABLE public.notification_push_actor_reservations ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.notification_push_actor_reservations FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.notification_push_actor_reservations TO service_role;

-- Suppression affects only push delivery. The in-app user_notifications row is retained.
ALTER TABLE public.notification_push_queue
  DROP CONSTRAINT IF EXISTS notification_push_queue_status_check;
ALTER TABLE public.notification_push_queue
  ADD CONSTRAINT notification_push_queue_status_check
  CHECK (status IN ('pending', 'processing', 'sent', 'failed', 'skipped_actor_cap'));

CREATE OR REPLACE FUNCTION public.reserve_notification_actor_push_slot(
  p_queue_id uuid,
  p_actor_limit integer DEFAULT 3
)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
SET row_security = off
AS $function$
DECLARE
  v_recipient_id uuid;
  v_sender_id uuid;
  v_actor_id uuid;
  v_event_type text;
  v_existing_status text;
  v_recent_reservations integer;
  v_limit integer := GREATEST(1, LEAST(COALESCE(p_actor_limit, 3), 10));
BEGIN
  SELECT COALESCE(
           (SELECT p.user_id FROM public.profiles p
            WHERE p.user_id = q.user_id OR p.id = q.user_id
            LIMIT 1),
           q.user_id
         ),
         n.sender_id,
         lower(COALESCE(n.event_type, ''))
  INTO v_recipient_id, v_sender_id, v_event_type
  FROM public.notification_push_queue q
  JOIN public.notifications n ON n.id = q.notification_id
  WHERE q.id = p_queue_id
  FOR UPDATE OF q;

  IF NOT FOUND THEN
    RETURN false;
  END IF;

  -- System, safety, moderation, support, and live-start alerts are exempt.
  IF v_sender_id IS NULL OR v_event_type IN (
    'verification_granted', 'moderation_report', 'moderation_feedback',
    'content_warning', 'support_update', 'report_received',
    'admin_announcement', 'admin_broadcast', 'release_approved', 'live_started'
  ) THEN
    RETURN true;
  END IF;

  SELECT COALESCE(p.user_id, v_sender_id)
  INTO v_actor_id
  FROM public.profiles p
  WHERE p.user_id = v_sender_id OR p.id = v_sender_id
  LIMIT 1;
  v_actor_id := COALESCE(v_actor_id, v_sender_id);

  PERFORM pg_advisory_xact_lock(
    pg_catalog.hashtextextended(
      'notification_push_actor:' || v_recipient_id::text || ':' || v_actor_id::text,
      0
    )
  );

  SELECT r.status
  INTO v_existing_status
  FROM public.notification_push_actor_reservations r
  WHERE r.queue_id = p_queue_id;

  IF v_existing_status IN ('reserved', 'sent') THEN
    RETURN true;
  END IF;

  SELECT count(*)::integer
  INTO v_recent_reservations
  FROM public.notification_push_actor_reservations r
  WHERE r.recipient_id = v_recipient_id
    AND r.actor_id = v_actor_id
    AND r.reserved_at >= now() - interval '24 hours'
    AND r.status IN ('reserved', 'sent')
    AND r.queue_id <> p_queue_id;

  IF v_recent_reservations >= v_limit THEN
    RETURN false;
  END IF;

  INSERT INTO public.notification_push_actor_reservations (
    queue_id, recipient_id, actor_id, reserved_at, status, completed_at
  ) VALUES (
    p_queue_id, v_recipient_id, v_actor_id, now(), 'reserved', NULL
  )
  ON CONFLICT (queue_id)
  DO UPDATE SET recipient_id = EXCLUDED.recipient_id,
                actor_id = EXCLUDED.actor_id,
                reserved_at = now(),
                status = 'reserved',
                completed_at = NULL
  WHERE public.notification_push_actor_reservations.status = 'released';

  RETURN true;
END;
$function$;

CREATE OR REPLACE FUNCTION public.complete_notification_actor_push_slot(
  p_queue_id uuid,
  p_succeeded boolean
)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
SET row_security = off
AS $function$
BEGIN
  UPDATE public.notification_push_actor_reservations
  SET status = CASE WHEN COALESCE(p_succeeded, false) THEN 'sent' ELSE 'released' END,
      completed_at = now()
  WHERE queue_id = p_queue_id
    AND status = 'reserved';
END;
$function$;

REVOKE ALL ON FUNCTION public.reserve_notification_actor_push_slot(uuid, integer) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.complete_notification_actor_push_slot(uuid, boolean) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reserve_notification_actor_push_slot(uuid, integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.complete_notification_actor_push_slot(uuid, boolean) TO service_role;

NOTIFY pgrst, 'reload schema';
COMMIT;
