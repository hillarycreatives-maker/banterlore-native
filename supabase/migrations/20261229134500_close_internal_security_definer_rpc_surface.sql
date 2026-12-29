-- These functions are database internals, not client RPC endpoints.
-- Remove residual grants from all trigger/event-trigger functions, including
-- legacy trigger functions that are no longer attached to an active trigger.
DO $$
DECLARE
  v_function record;
BEGIN
  FOR v_function IN
    SELECT p.oid::regprocedure AS signature
    FROM pg_proc p
    JOIN pg_namespace n ON n.oid = p.pronamespace
    WHERE n.nspname = 'public'
      AND p.prorettype IN ('trigger'::regtype, 'event_trigger'::regtype)
  LOOP
    EXECUTE format(
      'REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC, anon, authenticated',
      v_function.signature
    );
  END LOOP;
END
$$;

-- Notification preference lookup is only used by database-owned notification
-- generation and insertion routines. Direct callers could probe another user's
-- private mute settings by supplying their user ID.
REVOKE EXECUTE ON FUNCTION public.is_notification_muted(
  uuid, text, uuid, text, text
) FROM PUBLIC, anon, authenticated;
