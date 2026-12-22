-- ============================================================================
-- BanterLore: Keep persisted Notification Center rows and FCM pushes in sync.
--
-- Every new user_notifications row enters this outbox. The existing
-- send-notification function may deliver FCM directly; it marks successful
-- recipients in push_dispatched_at. The outbox worker sends only the remaining
-- notifications, covering SQL-trigger-created alerts and failed direct sends.
--
-- Required one-time setup:
--   1. Store a random secret in Supabase Vault as "push_dispatch_secret".
--   2. Set the same value as the Edge Function secret PUSH_DISPATCH_SECRET.
--   3. Deploy dispatch-notification-outbox (verify_jwt=false in config.toml).
-- ============================================================================
BEGIN;

CREATE SCHEMA IF NOT EXISTS extensions;
CREATE EXTENSION IF NOT EXISTS pg_net WITH SCHEMA extensions;
CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA extensions;
CREATE EXTENSION IF NOT EXISTS pg_cron;

ALTER TABLE public.user_notifications
  ADD COLUMN IF NOT EXISTS push_dispatched_at timestamptz;

CREATE TABLE IF NOT EXISTS public.push_notification_outbox (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_notification_id uuid NOT NULL UNIQUE
    REFERENCES public.user_notifications(id) ON DELETE CASCADE,
  user_id uuid NOT NULL,
  notification_id uuid NOT NULL,
  status text NOT NULL DEFAULT 'pending'
    CHECK (status IN ('pending', 'processing', 'sent', 'skipped_no_token', 'skipped_already_sent', 'failed')),
  attempts integer NOT NULL DEFAULT 0,
  last_error text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  next_attempt_at timestamptz NOT NULL DEFAULT now(),
  locked_at timestamptz,
  sent_at timestamptz
);

CREATE INDEX IF NOT EXISTS idx_push_notification_outbox_pending
  ON public.push_notification_outbox(status, next_attempt_at, created_at);

ALTER TABLE public.push_notification_outbox ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.push_notification_outbox FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON public.push_notification_outbox TO service_role;

-- The dispatcher is called asynchronously through pg_net. A missing Vault
-- secret is a safe no-op: rows remain pending until setup is completed.
CREATE OR REPLACE FUNCTION public.kick_notification_push_dispatch()
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, net, vault, pg_temp
AS $$
DECLARE
  v_secret text;
  v_anon_key text;
  v_timestamp text;
  v_signature text;
  v_payload jsonb := jsonb_build_object('batch_size', 100);
BEGIN
  IF to_regclass('vault.decrypted_secrets') IS NULL THEN
    RETURN;
  END IF;

  SELECT decrypted_secret
  INTO v_secret
  FROM vault.decrypted_secrets
  WHERE name = 'push_dispatch_secret'
  LIMIT 1;

  IF NULLIF(trim(COALESCE(v_secret, '')), '') IS NULL THEN
    RETURN;
  END IF;

  SELECT decrypted_secret
  INTO v_anon_key
  FROM vault.decrypted_secrets
  WHERE name = 'supabase_anon_key'
  LIMIT 1;

  IF NULLIF(trim(COALESCE(v_anon_key, '')), '') IS NULL THEN
    RETURN;
  END IF;

  v_timestamp := extract(epoch FROM now())::bigint::text;
  IF to_regprocedure('extensions.hmac(text,text,text)') IS NOT NULL THEN
    EXECUTE 'SELECT encode(extensions.hmac($1,$2,$3), ''hex'')'
      INTO v_signature
      USING v_timestamp || '.' || v_payload::text, v_secret, 'sha256';
  ELSIF to_regprocedure('public.hmac(text,text,text)') IS NOT NULL THEN
    EXECUTE 'SELECT encode(public.hmac($1,$2,$3), ''hex'')'
      INTO v_signature
      USING v_timestamp || '.' || v_payload::text, v_secret, 'sha256';
  ELSE
    RAISE WARNING 'BanterLore push dispatcher skipped: pgcrypto hmac function is unavailable';
    RETURN;
  END IF;

  PERFORM net.http_post(
    url := 'https://yjninmwqalgwkqbqythw.supabase.co/functions/v1/dispatch-notification-outbox',
    headers := jsonb_build_object(
      'Content-Type', 'application/json',
      'apikey', v_anon_key,
      'x-timestamp', v_timestamp,
      'x-signature', v_signature
    ),
    body := v_payload,
    timeout_milliseconds := 5000
  );
EXCEPTION WHEN OTHERS THEN
  -- Never block creation of an in-app notification if push dispatch is down.
  RAISE WARNING 'BanterLore push dispatcher kick failed: %', SQLERRM;
END;
$$;

REVOKE ALL ON FUNCTION public.kick_notification_push_dispatch() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.kick_notification_push_dispatch() TO service_role;

-- Re-used grouped notification rows represent a new event when created_at
-- advances. Reset the delivery marker so a fresh push can be attempted.
CREATE OR REPLACE FUNCTION public.reset_notification_push_delivery_marker()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $reset$
BEGIN
  IF NEW.created_at IS DISTINCT FROM OLD.created_at THEN
    NEW.push_dispatched_at := NULL;
  END IF;
  RETURN NEW;
END;
$reset$;

DROP TRIGGER IF EXISTS trg_reset_notification_push_delivery_marker ON public.user_notifications;
CREATE TRIGGER trg_reset_notification_push_delivery_marker
  BEFORE UPDATE OF created_at ON public.user_notifications
  FOR EACH ROW
  EXECUTE FUNCTION public.reset_notification_push_delivery_marker();

CREATE OR REPLACE FUNCTION public.enqueue_notification_push_outbox()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $enqueue$
BEGIN
  IF TG_OP = 'INSERT' THEN
    INSERT INTO public.push_notification_outbox (
      user_notification_id,
      user_id,
      notification_id
    )
    VALUES (NEW.id, NEW.user_id, NEW.notification_id)
    ON CONFLICT (user_notification_id) DO NOTHING;
  ELSE
    INSERT INTO public.push_notification_outbox (
      user_notification_id,
      user_id,
      notification_id,
      status,
      attempts,
      last_error,
      next_attempt_at,
      locked_at,
      sent_at,
      updated_at
    )
    VALUES (
      NEW.id, NEW.user_id, NEW.notification_id,
      'pending', 0, NULL, now(), NULL, NULL, now()
    )
    ON CONFLICT (user_notification_id) DO UPDATE
      SET status = 'pending',
          attempts = 0,
          last_error = NULL,
          next_attempt_at = now(),
          locked_at = NULL,
          sent_at = NULL,
          created_at = now(),
          updated_at = now();
  END IF;

  -- The 30-second cron worker batches recipients; avoid one HTTP request
  -- for every row when a single alert fans out to many followers.
  RETURN NEW;
END;
$enqueue$;

DROP TRIGGER IF EXISTS trg_enqueue_notification_push_outbox ON public.user_notifications;
CREATE TRIGGER trg_enqueue_notification_push_outbox
  AFTER INSERT OR UPDATE OF created_at ON public.user_notifications
  FOR EACH ROW
  EXECUTE FUNCTION public.enqueue_notification_push_outbox();

-- Claim rows atomically so simultaneous webhook and cron invocations cannot
-- send the same notification twice. A stale processing lock can be reclaimed.
CREATE OR REPLACE FUNCTION public.claim_notification_push_outbox(p_batch_size integer DEFAULT 100)
RETURNS TABLE (
  outbox_id uuid,
  user_notification_id uuid,
  user_id uuid,
  notification_id uuid,
  attempts integer
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
SET row_security = off
AS $$
BEGIN
  RETURN QUERY
  WITH picked AS (
    SELECT q.id
    FROM public.push_notification_outbox q
    WHERE q.attempts < 10
      AND (
        (q.status = 'pending' AND q.next_attempt_at <= now()
          AND q.created_at <= now() - interval '20 seconds')
        OR
        (q.status = 'processing' AND q.locked_at < now() - interval '5 minutes')
      )
    ORDER BY q.created_at ASC
    LIMIT GREATEST(1, LEAST(COALESCE(p_batch_size, 100), 500))
    FOR UPDATE SKIP LOCKED
  ),
  claimed AS (
    UPDATE public.push_notification_outbox q
    SET status = 'processing',
        attempts = q.attempts + 1,
        locked_at = now(),
        updated_at = now(),
        last_error = NULL
    FROM picked
    WHERE q.id = picked.id
    RETURNING q.id, q.user_notification_id, q.user_id, q.notification_id, q.attempts
  )
  SELECT claimed.id, claimed.user_notification_id, claimed.user_id,
         claimed.notification_id, claimed.attempts
  FROM claimed;
END;
$$;

REVOKE ALL ON FUNCTION public.claim_notification_push_outbox(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.claim_notification_push_outbox(integer) TO service_role;

-- Retry missed kicks and transient FCM errors every 30 seconds.
DO $$
DECLARE
  v_job_id bigint;
BEGIN
  IF to_regclass('cron.job') IS NOT NULL THEN
    FOR v_job_id IN
      SELECT jobid FROM cron.job
      WHERE jobname = 'banterlore-notification-push-dispatch'
    LOOP
      PERFORM cron.unschedule(v_job_id);
    END LOOP;

    PERFORM cron.schedule(
      'banterlore-notification-push-dispatch',
      '30 seconds',
      'SELECT public.kick_notification_push_dispatch();'
    );

    FOR v_job_id IN
      SELECT jobid FROM cron.job
      WHERE jobname = 'banterlore-notification-push-outbox-cleanup'
    LOOP
      PERFORM cron.unschedule(v_job_id);
    END LOOP;

    PERFORM cron.schedule(
      'banterlore-notification-push-outbox-cleanup',
      '0 3 * * *',
      'DELETE FROM public.push_notification_outbox WHERE status IN (''sent'',''skipped_no_token'',''skipped_already_sent'',''failed'') AND created_at < now() - interval ''30 days'';'
    );
  END IF;
END;
$$;

COMMIT;
